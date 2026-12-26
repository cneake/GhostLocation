import ctypes, os, sys
from ctypes import wintypes
import ctypes.wintypes as wt

target = sys.argv[1]

ram = ctypes.windll.rstrtmgr

CCH_RM_MAX_APP_NAME = 255
CCH_RM_MAX_SVC_NAME = 63

class FILETIME(ctypes.Structure):
    _fields_ = [("dwLowDateTime", wintypes.DWORD), ("dwHighDateTime", wintypes.DWORD)]

class RM_UNIQUE_PROCESS(ctypes.Structure):
    _fields_ = [("dwProcessId", wintypes.DWORD), ("ProcessStartTime", FILETIME)]

class RM_PROCESS_INFO(ctypes.Structure):
    _fields_ = [
        ("Process", RM_UNIQUE_PROCESS),
        ("strAppName", ctypes.c_wchar * (CCH_RM_MAX_APP_NAME + 1)),
        ("strServiceShortName", ctypes.c_wchar * (CCH_RM_MAX_SVC_NAME + 1)),
        ("ApplicationType", wintypes.ULONG),
        ("AppStatus", wintypes.ULONG),
        ("TSSessionId", wintypes.ULONG),
        ("bRestartable", ctypes.c_int),
    ]

session = wintypes.DWORD(0)
res = ram.RmStartSession(ctypes.byref(session), 0, ctypes.create_unicode_buffer(100))
if res != 0:
    print("RmStartSession fail", res); sys.exit(1)

path_buf = ctypes.create_unicode_buffer(target)
res = ram.RmRegisterResources(session, 1, ctypes.byref(ctypes.c_wchar_p(target)), 0, None, 0, None)
if res != 0:
    print("RmRegisterResources fail", res); sys.exit(1)

needed = wintypes.DWORD(0)
count = wintypes.DWORD(0)
reboot = wintypes.DWORD(0)
res = ram.RmGetList(session, ctypes.byref(needed), ctypes.byref(count), None, ctypes.byref(reboot))
if res == 234:  # ERROR_MORE_DATA
    infos = (RM_PROCESS_INFO * needed.value)()
    count = wintypes.DWORD(needed.value)
    res = ram.RmGetList(session, ctypes.byref(needed), ctypes.byref(count), infos, ctypes.byref(reboot))
    if res == 0:
        print("Processes holding:", target)
        for i in range(count.value):
            print("  PID=%d  NAME=%s" % (infos[i].Process.dwProcessId, infos[i].strAppName))
        if count.value == 0:
            print("  (none found - no process has it open)")
    else:
        print("RmGetList(2) fail", res)
else:
    print("RmGetList res=", res, "needed=", needed.value)

ram.RmEndSession(session)
