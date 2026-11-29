# Burger Studio Lab — 1-CORE (โครงหลัก)
> ตัดสินใจแล้ว ใช้ได้แล้ว ใช้ทุกครั้ง **ไม่ต้องอ่านตอนทำงานส่วนอื่น** แก้เมื่อเจ้าของสั่งย้ายจาก 3-NEXT เท่านั้น
> รายละเอียดเต็ม (อ่านเมื่อจำเป็นจริง): `CLAUDE.md` (แผนที่โค้ด), `.claude/skills/makerhip-working-rules/DECISIONS.md`, `tools/vacuum_check/README.md`

## ตัวตน
- แอป Android groovebox (Kotlin ~29 000 บรรทัด ไม่ใช้ Compose) เล่นคู่ FM-1 และเฟิร์มแวร์ STACK; สาย Lab (3.x)
- repo perawoga2-coder/fm1burger; สาขาทำงาน ccr-94587bba-xqg4fh (ห้าม push main); เลขรุ่นใน build.gradle.kts (versionCode + versionName) ขึ้นใหม่ทุก build
- แพ็กเกจ com.makerhip.burgerstudio.lab (16 Track: com.makerhip.track16.studio); INBOX authority com.makerhip.burgerstudio.inbox, permission com.makerhip.studio.permission.INBOX
- เซ็นด้วยกุญแจ Maker Hip จาก GitHub Secrets (SHA-256 F3:D4:07:4B:…:EA:44:90) ตั้งแต่ 3.66; กุญแจ/รหัสอยู่ใน Secrets เท่านั้น
- ปุ่มดาวน์โหลดบนเว็บ Maker Hip เปลี่ยนเมื่อเจ้าของสั่งเท่านั้น

## แกนที่ล็อกแล้ว
- limiter ที่ master (3.59); BACKUP EVERYTHING / RESTORE ในหน้า Setup (3.65)
- VACUUM ดึงเพลง STACK ทั้งเพลง: CLEAR EVERYTHING / LANES 1–8 / DIRECT SPLIT; รองรับลูปหลายบาร์และลูปแทร็ก 7; ลบช่อง MY ได้; อ่าน STACK สูงสุด 4 หน้า
- ความยาวแพทเทิร์น 1, 2, 4, 8 บาร์ ใช้ได้ (3.63)
- ส่งแซมเปิลเข้า MY 1–3 ผ่าน USB MIDI
- ปุ่มแทร็ก: R = อัดไมค์, S = แซมเปิล FM-1 (อัดทันที ≤60 วิ), L = โหลดจากที่เก็บ
- ทุกแหล่งเสียงใหม่ต้องเข้า Mixer + การอัดมิกซ์สด
- เสียงพูดที่เจ้าของอัดเองไม่แจกไปกับเฟิร์มแวร์

## ด่านตรวจ
บั๊ก→เช็คตกก่อน / คอมไพล์ JVM + VacuumCheck ต้อง ALL OK / ลองกรณีใช้จริง / push สาขา ccr รอ build.yml / โหลด APK เช็คกุญแจ+เลขรุ่น / ส่งลิงก์ในกล่องโค้ด

## ห้ามเด็ดขาด
- ห้ามบอกให้ลง APK เก่าทับใหม่ (เคยเกือบเสียงาน 3.61 ทับ 3.62) — ย้อนด้วยรุ่นใหม่แทน
- ห้ามใส่ token/รหัส/กุญแจในไฟล์/commit/ข้อความ; ห้ามส่งข้อมูลส่วนตัวเจ้าของออก

## ⚠ ข้อมูลขัดกันที่ต้องให้เจ้าของยืนยัน
- CLAUDE.md ข้อ 5 (Build and check) ยังบอกให้เช็คกุญแจ B7:C6:…:3D:B6 แต่หัวข้อ Known บอกว่าตั้งแต่ 3.66 ใช้ F3:D4:… (B7:C6 คือกุญแจเก่าที่เปิดเผยแล้ว) — แฟ้มนี้ใช้ F3:D4 ตามข้อมูลใหม่
