import json, re, sys, os
from datetime import datetime
from zoneinfo import ZoneInfo
import requests
from bs4 import BeautifulSoup

HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
    "Accept-Language": "ar-EG,ar;q=0.9,en;q=0.8",
}

# المصادر بالترتيب: أول مصدر يطلع أرقام سليمة هو اللي بيتاخد.
# لإضافة مصدر ثاني انسخ نفس الشكل وغيّر الرابط والـ regex.
SOURCES = [
    {
        "name": "edahabapp",
        "url": "https://edahabapp.com/",
        "k24": r"الذهب عيار\s*24\s+([\d,]+)\s*جنيه\s+([\d,]+)\s*جنيه",
        "k21": r"الذهب عيار\s*21\s+([\d,]+)\s*جنيه\s+([\d,]+)\s*جنيه",
    },
]


def fetch(src):
    r = requests.get(src["url"], headers=HEADERS, timeout=20)
    r.raise_for_status()
    text = BeautifulSoup(r.text, "html.parser").get_text(" ", strip=True)
    out = {}
    for key in ("k21", "k24"):
        m = re.search(src[key], text)
        out[key] = int(m.group(1).replace(",", "")) if m else None
        out["b" + key[1:]] = int(m.group(2).replace(",", "")) if m else None
    out["fx"] = fx_from_text(text)
    return out


def fx_from_text(text):
    """أسعار العملات الرسمية من نفس صفحة eDahab (جنيه لكل وحدة)."""
    try:
        vals = {}
        for c in ("USD", "AED", "SAR"):
            m = re.search(r"\b" + c + r"\b\s+[^\d]{0,40}?([\d,]+(?:\.\d+)?)\s*جنيه", text)
            if not m:
                return None
            vals[c] = float(m.group(1).replace(",", ""))
        usd = vals["USD"]
        if not (20 < usd < 500):
            return None
        if abs(vals["AED"] * 3.6725 / usd - 1) > 0.05 or abs(vals["SAR"] * 3.75 / usd - 1) > 0.05:
            return None
        return {k: round(v, 4) for k, v in vals.items()}
    except Exception:
        return None


def fetch_fx():
    """أسعار صرف الدولار والدرهم والريال بالجنيه (جنيه لكل وحدة). لو فشلت ما بتوقف التحديث."""
    try:
        r = requests.get("https://open.er-api.com/v6/latest/USD", timeout=20)
        r.raise_for_status()
        rates = r.json()["rates"]
        egp = float(rates["EGP"])
        return {
            "USD": round(egp, 4),
            "AED": round(egp / float(rates["AED"]), 4),
            "SAR": round(egp / float(rates["SAR"]), 4),
        }
    except Exception as e:
        print("fx فشل:", e)
        return None


def update_history(v, fx):
    """نقطة سعر واحدة كل 6 ساعات في history.json (لرسم تطور المجموع)."""
    try:
        cairo = ZoneInfo("Africa/Cairo")
        now = datetime.now(cairo)

        def slot(d):
            return d.replace(hour=d.hour // 6 * 6, minute=0, second=0, microsecond=0)

        try:
            hist = json.load(open("history.json", encoding="utf-8"))
        except Exception:
            hist = {"v": 1, "points": []}
        pts = hist.get("points", [])
        if pts:
            last = datetime.fromisoformat(pts[-1]["t"]).astimezone(cairo)
            if slot(last) >= slot(now):
                return
        f = fx or {}
        pts.append({
            "t": now.isoformat(timespec="seconds"),
            "k21": v["k21"], "k24": v["k24"],
            "usd": f.get("USD"), "aed": f.get("AED"), "sar": f.get("SAR"),
        })
        hist["points"] = pts[-1500:]
        with open("history.json", "w", encoding="utf-8") as fh:
            json.dump(hist, fh, ensure_ascii=False, separators=(",", ":"))
        print("history: نقطة جديدة، الإجمالي", len(hist["points"]))
    except Exception as e:
        print("history فشل:", e)


def valid(v):
    a, b = v["k21"], v["k24"]
    if not a or not b:
        return False
    if not (500 < a < 100000 and 500 < b < 100000):
        return False
    # 24 لازم تبقى حوالي 21 × 8/7، ده بيكشف لو الـ regex سحب رقم غلط
    return abs(b / a - 8 / 7) < 0.04


def main():
    result = None
    for src in SOURCES:
        try:
            v = fetch(src)
            if valid(v):
                result = (src["name"], v)
                break
            print(f"[{src['name']}] قيم غير سليمة: {v}")
        except Exception as e:
            print(f"[{src['name']}] فشل: {e}")

    if not result:
        print("كل المصادر فشلت، prices.json لم يتغير")
        sys.exit(1)

    name, v = result
    old = {}
    if os.path.exists("prices.json"):
        try:
            old = json.load(open("prices.json", encoding="utf-8"))
        except Exception:
            old = {}
    fx = v.get("fx") or fetch_fx() or old.get("fx")
    update_history(v, fx)
    if old:
        try:
            if (int(old.get("karat_21", 0)) == v["k21"] and int(old.get("karat_24", 0)) == v["k24"]
                    and old.get("karat_21_buy") == v["b21"] and old.get("karat_24_buy") == v["b24"]
                    and old.get("fx") == fx):
                print("الأسعار لم تتغير")
                return
        except Exception:
            pass

    data = {
        "updated_at": datetime.now(ZoneInfo("Africa/Cairo")).isoformat(timespec="seconds"),
        "source": name,
        "karat_21": v["k21"],
        "karat_24": v["k24"],
        "karat_21_buy": v["b21"],
        "karat_24_buy": v["b24"],
        "fx": fx,
        "fx_source": "edahabapp" if v.get("fx") else "open.er-api.com",
    }
    with open("prices.json", "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    print("تم التحديث:", data)


if __name__ == "__main__":
    main()
