"""Run a child process on a private, never-switched-to Win32 desktop with no window or focus."""
import ctypes
from ctypes import wintypes
try:
    import msvcrt
except ImportError:  # Non-Windows imports (e.g. unit test discovery on Linux)
    msvcrt = None
import os
import subprocess
import time

GENERIC_ALL = 0x10000000
UOI_NAME = 2
STARTF_USESHOWWINDOW = 0x00000001
STARTF_USESTDHANDLES = 0x00000100
SW_HIDE = 0
CREATE_UNICODE_ENVIRONMENT = 0x00000400
CREATE_NO_WINDOW = 0x08000000
DUPLICATE_SAME_ACCESS = 0x00000002
WAIT_TIMEOUT = 0x00000102
WAIT_FAILED = 0xFFFFFFFF


class STARTUPINFOW(ctypes.Structure):
    _fields_ = [
        ("cb", wintypes.DWORD),
        ("lpReserved", wintypes.LPWSTR),
        ("lpDesktop", wintypes.LPWSTR),
        ("lpTitle", wintypes.LPWSTR),
        ("dwX", wintypes.DWORD),
        ("dwY", wintypes.DWORD),
        ("dwXSize", wintypes.DWORD),
        ("dwYSize", wintypes.DWORD),
        ("dwXCountChars", wintypes.DWORD),
        ("dwYCountChars", wintypes.DWORD),
        ("dwFillAttribute", wintypes.DWORD),
        ("dwFlags", wintypes.DWORD),
        ("wShowWindow", wintypes.WORD),
        ("cbReserved2", wintypes.WORD),
        ("lpReserved2", ctypes.POINTER(ctypes.c_byte)),
        ("hStdInput", wintypes.HANDLE),
        ("hStdOutput", wintypes.HANDLE),
        ("hStdError", wintypes.HANDLE),
    ]


class PROCESS_INFORMATION(ctypes.Structure):
    _fields_ = [
        ("hProcess", wintypes.HANDLE),
        ("hThread", wintypes.HANDLE),
        ("dwProcessId", wintypes.DWORD),
        ("dwThreadId", wintypes.DWORD),
    ]


def _win32_apis():
    if os.name != "nt":
        raise RuntimeError("hidden_desktop requires Windows")
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

    user32.CreateDesktopW.argtypes = [
        wintypes.LPCWSTR, wintypes.LPCWSTR, ctypes.c_void_p,
        wintypes.DWORD, wintypes.DWORD, ctypes.c_void_p,
    ]
    user32.CreateDesktopW.restype = wintypes.HANDLE
    user32.CloseDesktop.argtypes = [wintypes.HANDLE]
    user32.CloseDesktop.restype = wintypes.BOOL
    user32.GetThreadDesktop.argtypes = [wintypes.DWORD]
    user32.GetThreadDesktop.restype = wintypes.HANDLE
    user32.GetUserObjectInformationW.argtypes = [
        wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p,
        wintypes.DWORD, ctypes.POINTER(wintypes.DWORD),
    ]
    user32.GetUserObjectInformationW.restype = wintypes.BOOL

    kernel32.GetCurrentThreadId.argtypes = []
    kernel32.GetCurrentThreadId.restype = wintypes.DWORD
    kernel32.GetCurrentProcess.argtypes = []
    kernel32.GetCurrentProcess.restype = wintypes.HANDLE
    kernel32.DuplicateHandle.argtypes = [
        wintypes.HANDLE, wintypes.HANDLE, wintypes.HANDLE,
        ctypes.POINTER(wintypes.HANDLE), wintypes.DWORD, wintypes.BOOL, wintypes.DWORD,
    ]
    kernel32.DuplicateHandle.restype = wintypes.BOOL
    kernel32.CreateProcessW.argtypes = [
        wintypes.LPCWSTR, wintypes.LPWSTR, ctypes.c_void_p, ctypes.c_void_p,
        wintypes.BOOL, wintypes.DWORD, ctypes.c_void_p, wintypes.LPCWSTR,
        ctypes.POINTER(STARTUPINFOW), ctypes.POINTER(PROCESS_INFORMATION),
    ]
    kernel32.CreateProcessW.restype = wintypes.BOOL
    kernel32.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    kernel32.WaitForSingleObject.restype = wintypes.DWORD
    kernel32.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    kernel32.GetExitCodeProcess.restype = wintypes.BOOL
    kernel32.TerminateProcess.argtypes = [wintypes.HANDLE, wintypes.UINT]
    kernel32.TerminateProcess.restype = wintypes.BOOL
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel32.CloseHandle.restype = wintypes.BOOL
    return user32, kernel32


def current_desktop_name():
    """Return the Win32 desktop name attached to the calling thread."""
    user32, kernel32 = _win32_apis()
    hdesk = user32.GetThreadDesktop(kernel32.GetCurrentThreadId())
    if not hdesk:
        raise ctypes.WinError(ctypes.get_last_error())
    buf = ctypes.create_unicode_buffer(256)
    needed = wintypes.DWORD()
    if not user32.GetUserObjectInformationW(hdesk, UOI_NAME, buf, ctypes.sizeof(buf), ctypes.byref(needed)):
        raise ctypes.WinError(ctypes.get_last_error())
    return buf.value


def _dup_inheritable(kernel32, cur_proc, fd):
    dup = wintypes.HANDLE()
    raw = msvcrt.get_osfhandle(fd)
    if not kernel32.DuplicateHandle(cur_proc, wintypes.HANDLE(raw), cur_proc, ctypes.byref(dup), 0, True, DUPLICATE_SAME_ACCESS):
        raise ctypes.WinError(ctypes.get_last_error())
    return dup


def run_hidden_desktop(command, cwd, stdout_file, env=None, desktop_name=None, timeout_sec=None):
    """Run a child process on a private, never-switched-to Win32 desktop with no focus stealing."""
    user32, kernel32 = _win32_apis()
    desktop = desktop_name or f"modporter-hidden-{os.getpid()}"
    hdesk = user32.CreateDesktopW(desktop, None, None, 0, GENERIC_ALL, None)
    if not hdesk:
        raise ctypes.WinError(ctypes.get_last_error())

    cmdline = subprocess.list2cmdline([str(part) for part in command])
    cmd_buf = ctypes.create_unicode_buffer(cmdline)
    flags = CREATE_NO_WINDOW
    env_buf = None
    if env is not None:
        env_text = "\0".join(f"{k}={v}" for k, v in env.items()) + "\0\0"
        env_bytes = env_text.encode("utf-16le")
        env_buf = ctypes.create_string_buffer(env_bytes, len(env_bytes))
        flags |= CREATE_UNICODE_ENVIRONMENT

    cur_proc = kernel32.GetCurrentProcess()
    null_in = None
    dup_in = dup_out = dup_err = None
    pi = PROCESS_INFORMATION()
    started = False
    try:
        null_in = open(os.devnull, "rb")
        dup_in = _dup_inheritable(kernel32, cur_proc, null_in.fileno())
        stdout_file.flush()
        dup_out = _dup_inheritable(kernel32, cur_proc, stdout_file.fileno())
        dup_err = _dup_inheritable(kernel32, cur_proc, stdout_file.fileno())

        si = STARTUPINFOW()
        si.cb = ctypes.sizeof(STARTUPINFOW)
        si.lpDesktop = desktop
        si.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW
        si.wShowWindow = SW_HIDE
        si.hStdInput = dup_in
        si.hStdOutput = dup_out
        si.hStdError = dup_err

        if not kernel32.CreateProcessW(
            None, cmd_buf, None, None, True, flags,
            ctypes.cast(env_buf, ctypes.c_void_p) if env_buf is not None else None,
            str(cwd), ctypes.byref(si), ctypes.byref(pi),
        ):
            raise ctypes.WinError(ctypes.get_last_error())
        started = True

        for h in (dup_in, dup_out, dup_err):
            kernel32.CloseHandle(h)
        dup_in = dup_out = dup_err = None
        null_in.close()
        null_in = None

        deadline = (time.monotonic() + timeout_sec) if timeout_sec is not None else None
        while True:
            rc = kernel32.WaitForSingleObject(pi.hProcess, 250)
            if rc == 0:
                break
            if rc == WAIT_TIMEOUT:
                if deadline is not None and time.monotonic() > deadline:
                    raise TimeoutError(f"Hidden-desktop process timed out after {timeout_sec}s")
                continue
            if rc == WAIT_FAILED:
                raise ctypes.WinError(ctypes.get_last_error())
            raise OSError(f"Unexpected WaitForSingleObject result: {rc}")

        exit_code = wintypes.DWORD()
        if not kernel32.GetExitCodeProcess(pi.hProcess, ctypes.byref(exit_code)):
            raise ctypes.WinError(ctypes.get_last_error())
        return int(ctypes.c_int32(exit_code.value).value)
    except BaseException:
        if started and pi.hProcess:
            kernel32.TerminateProcess(pi.hProcess, 1)
        raise
    finally:
        for h in (dup_in, dup_out, dup_err):
            if h:
                kernel32.CloseHandle(h)
        if null_in is not None:
            null_in.close()
        if pi.hThread:
            kernel32.CloseHandle(pi.hThread)
        if pi.hProcess:
            kernel32.CloseHandle(pi.hProcess)
        user32.CloseDesktop(hdesk)
