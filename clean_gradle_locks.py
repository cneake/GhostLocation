import os, subprocess, sys

targets = [
    r"C:\Users\Administrator\.gradle\native",
    r"C:\Users\Administrator\.gradle\daemon\8.5",
]

for root_dir in targets:
    if not os.path.isdir(root_dir):
        print("SKIP (missing):", root_dir)
        continue
    for dirpath, dirnames, filenames in os.walk(root_dir, topdown=False):
        for name in filenames:
            p = os.path.join(dirpath, name)
            try:
                subprocess.run(["icacls", p, "/reset"], capture_output=True)
                os.remove(p)
                print("DEL :", p)
            except Exception as e:
                print("FAIL:", p, e)
        for name in dirnames:
            d = os.path.join(dirpath, name)
            try:
                os.rmdir(d)
            except Exception as e:
                print("RMDIR FAIL:", d, e)
    try:
        os.rmdir(root_dir)
        print("RMDIR:", root_dir)
    except Exception as e:
        print("RMDIR FAIL:", root_dir, e)
print("DONE")
