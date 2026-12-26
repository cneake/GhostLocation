import os, subprocess

root_dir = r"D:\GhostLocation\.gradle"
if not os.path.isdir(root_dir):
    print("missing:", root_dir)
else:
    for dirpath, dirnames, filenames in os.walk(root_dir, topdown=False):
        for name in filenames:
            p = os.path.join(dirpath, name)
            try:
                subprocess.run(["icacls", p, "/reset"], capture_output=True)
                os.remove(p)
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
        print("removed:", root_dir)
    except Exception as e:
        print("root rmdir fail:", e)
print("DONE")
