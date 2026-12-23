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
CREATE_SUSPENDED = 0x00000004
CREATE_UNICODE_ENVIRONMENT = 0x00000400
CREATE_NO_WINDOW = 0x08000000
DUPLICATE_SAME_ACCESS = 0x00000002
WAIT_TIMEOUT = 0x00000102
WAIT_FAILED = 0xFFFFFFFF
JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000
JOB_OBJECT_EXTENDED_LIMIT_INFORMATION = 9


class HiddenDesktopTimeoutError(TimeoutError):
    """Raised when an isolated hidden-desktop process exceeds timeout_sec."""


class HiddenDesktopAbortedError(RuntimeError):
    """Raised when abort_check triggers termination of an isolated hidden-desktop process."""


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


class JOBOBJECT_BASIC_LIMIT_INFORMATION(ctypes.Structure):
    _fields_ = [
        ("PerProcessUserTimeLimit", ctypes.c_int64),
        ("PerJobUserTimeLimit", ctypes.c_int64),
        ("LimitFlags", wintypes.DWORD),
        ("MinimumWorkingSetSize", ctypes.c_size_t),
        ("MaximumWorkingSetSize", ctypes.c_size_t),
        ("ActiveProcessLimit", wintypes.DWORD),
        ("Affinity", ctypes.c_size_t),
        ("PriorityClass", wintypes.DWORD),
        ("SchedulingClass", wintypes.DWORD),
    ]


class IO_COUNTERS(ctypes.Structure):
    _fields_ = [
        ("ReadOperationCount", ctypes.c_uint64),
        ("WriteOperationCount", ctypes.c_uint64),
        ("OtherOperationCount", ctypes.c_uint64),
        ("ReadTransferCount", ctypes.c_uint64),
        ("WriteTransferCount", ctypes.c_uint64),
        ("OtherTransferCount", ctypes.c_uint64),
    ]


class JOBOBJECT_EXTENDED_LIMIT_INFORMATION(ctypes.Structure):
    _fields_ = [
        ("BasicLimitInformation", JOBOBJECT_BASIC_LIMIT_INFORMATION),
        ("IoInfo", IO_COUNTERS),
        ("ProcessMemoryLimit", ctypes.c_size_t),
        ("JobMemoryLimit", ctypes.c_size_t),
        ("PeakProcessMemoryUsed", ctypes.c_size_t),
        ("PeakJobMemoryUsed", ctypes.c_size_t),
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
    kernel32.CreateJobObjectW.argtypes = [ctypes.c_void_p, wintypes.LPCWSTR]
    kernel32.CreateJobObjectW.restype = wintypes.HANDLE
    kernel32.SetInformationJobObject.argtypes = [
        wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD,
    ]
    kernel32.SetInformationJobObject.restype = wintypes.BOOL
    kernel32.AssignProcessToJobObject.argtypes = [wintypes.HANDLE, wintypes.HANDLE]
    kernel32.AssignProcessToJobObject.restype = wintypes.BOOL
    kernel32.TerminateJobObject.argtypes = [wintypes.HANDLE, wintypes.UINT]
    kernel32.TerminateJobObject.restype = wintypes.BOOL
    kernel32.ResumeThread.argtypes = [wintypes.HANDLE]
    kernel32.ResumeThread.restype = wintypes.DWORD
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


def _terminate_process(kernel32, h_process, h_job=None):
    if h_job:
        kernel32.TerminateJobObject(h_job, 1)
    if h_process:
        kernel32.TerminateProcess(h_process, 1)
        kernel32.WaitForSingleObject(h_process, 5000)


def run_hidden_desktop(
    command,
    cwd,
    stdout_file,
    env=None,
    desktop_name=None,
    timeout_sec=None,
    abort_check=None,
    poll_interval_ms=250,
):
    """Launch command on a private non-switched Win32 desktop and return its exit code."""
    if timeout_sec is not None and timeout_sec <= 0:
        raise ValueError(f"timeout_sec must be positive, got {timeout_sec!r}")
    wait_ms = max(10, int(poll_interval_ms))

    user32, kernel32 = _win32_apis()
    desktop = desktop_name or f"modporter-hidden-{os.getpid()}"
    hdesk = user32.CreateDesktopW(desktop, None, None, 0, GENERIC_ALL, None)
    if not hdesk:
        raise ctypes.WinError(ctypes.get_last_error())

    cmdline = subprocess.list2cmdline([str(part) for part in command])
    cmd_buf = ctypes.create_unicode_buffer(cmdline)
    flags = CREATE_NO_WINDOW | CREATE_SUSPENDED
    env_buf = None
    if env is not None:
        env_text = "\0".join(f"{k}={v}" for k, v in env.items()) + "\0\0"
        env_bytes = env_text.encode("utf-16le")
        env_buf = ctypes.create_string_buffer(env_bytes, len(env_bytes))
        flags |= CREATE_UNICODE_ENVIRONMENT

    cur_proc = kernel32.GetCurrentProcess()
    null_in = None
    dup_in = dup_out = dup_err = None
    h_job = None
    pi = PROCESS_INFORMATION()
    started = False
    try:
        h_job = kernel32.CreateJobObjectW(None, None)
        if not h_job:
            raise ctypes.WinError(ctypes.get_last_error())
        job_info = JOBOBJECT_EXTENDED_LIMIT_INFORMATION()
        job_info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
        if not kernel32.SetInformationJobObject(
            h_job,
            JOB_OBJECT_EXTENDED_LIMIT_INFORMATION,
            ctypes.byref(job_info),
            ctypes.sizeof(job_info),
        ):
            raise ctypes.WinError(ctypes.get_last_error())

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

        if not kernel32.AssignProcessToJobObject(h_job, pi.hProcess):
            raise ctypes.WinError(ctypes.get_last_error())
        if kernel32.ResumeThread(pi.hThread) == 0xFFFFFFFF:
            raise ctypes.WinError(ctypes.get_last_error())

        for h in (dup_in, dup_out, dup_err):
            kernel32.CloseHandle(h)
        dup_in = dup_out = dup_err = None
        null_in.close()
        null_in = None

        deadline = (time.monotonic() + float(timeout_sec)) if timeout_sec is not None else None
        while True:
            rc = kernel32.WaitForSingleObject(pi.hProcess, wait_ms)
            if rc == 0:
                break
            if rc == WAIT_TIMEOUT:
                if abort_check is not None:
                    reason = abort_check()
                    if reason:
                        _terminate_process(kernel32, pi.hProcess, h_job)
                        detail = reason if isinstance(reason, str) else "abort requested"
                        raise HiddenDesktopAbortedError(
                            f"Terminated isolated hidden-desktop process (pid={pi.dwProcessId}): {detail}"
                        )
                if deadline is not None and time.monotonic() >= deadline:
                    _terminate_process(kernel32, pi.hProcess, h_job)
                    raise HiddenDesktopTimeoutError(
                        f"Isolated hidden-desktop process (pid={pi.dwProcessId}) timed out after {timeout_sec}s"
                    )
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
            _terminate_process(kernel32, pi.hProcess, h_job)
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
        if h_job:
            kernel32.CloseHandle(h_job)
        user32.CloseDesktop(hdesk)
