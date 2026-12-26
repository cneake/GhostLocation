"""扫描 APK 内是否残留高德 Web 服务 Key 明文。

用法: python scan_amap_key.py <apk路径> [更多apk...]
原理: Key 是 ASCII 常量，DEX 中以 MUTF-8 存放，ASCII 部分与原文一致，
      直接按字节搜索即可（R8 改名类名但不加密字符串常量）。
"""
import sys
import zipfile

KEY = b"ab7ca02c8bff05b28c38a9a0e308d7f0"
URL_HINT = b"restapi.amap.com"


def scan(apk: str) -> None:
    print(f"\n=== {apk} ===")
    try:
        z = zipfile.ZipFile(apk)
    except Exception as e:
        print("  打开失败:", e)
        return

    hit_key, hit_url = [], []
    for name in z.namelist():
        if not (name.endswith(".dex") or name.endswith(".arsc") or name.endswith(".xml")):
            continue
        try:
            data = z.read(name)
        except Exception:
            continue
        if KEY in data:
            hit_key.append(name)
        if URL_HINT in data:
            hit_url.append(name)

    print(f"  Key 明文残留 : {'❌ 是 → ' + ', '.join(hit_key) if hit_key else '✅ 未找到'}")
    print(f"  高德接口域名 : {'❌ 是 → ' + ', '.join(hit_url) if hit_url else '✅ 未找到'}")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(1)
    for p in sys.argv[1:]:
        scan(p)
