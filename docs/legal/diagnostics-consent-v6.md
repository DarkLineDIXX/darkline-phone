# DarkLine Phone — DP-DIAG-6 / Diagnostikaga rozilik

> **ИНФОРМАЦИОННАЯ РЕДАКЦИЯ ДЛЯ ОГРАНИЧЕННОГО ТЕСТИРОВАНИЯ / CHEKLANGAN SINOV UCHUN AXBOROT TAHRIRI.** Редакция 6 подготовлена 28.12.2026. Публикуется для ознакомления и проверки; не устанавливает подтвержденную законность внешней обработки и не объявляет документы вступившими в силу. Дата подготовки не является датой вступления в силу; фактическая дата официального вступления в силу будет объявлена отдельно после правового согласования. / 6-tahrir 28.12.2026 kuni tayyorlangan. Tanishish va tekshirish uchun eʼlon qilinadi; tashqi ishlovning qonuniyligini tasdiqlamaydi va hujjatlar kuchga kirganini bildirmaydi. Tayyorlangan sana kuchga kirish sanasi emas; rasmiy kuchga kirishning haqiqiy sanasi huquqiy kelishuvdan keyin alohida eʼlon qilinadi.

[Пакет документов / Hujjatlar](README.md) · [Условия / Shartlar](terms.md) · [Конфиденциальность / Maxfiylik](privacy.md) · [Диагностика / Diagnostika](diagnostics-consent.md)

**Область применения / Qoʻllanish sohasi:** редакция описывает опубликованную 1.1.0 (исходный снимок `0d315e8b0906e0e9c0134469eb600d3543fc1530`) и подготовляемую версию 1.1.1. Положения об экране первого ознакомления и отдельном подтверждении отправки диагностики относятся только к версии 1.1.1 после её установки; в версии 1.1.0 эти функции не реализованы. / Ushbu tahrir eʼlon qilingan 1.1.0-versiya (yuqoridagi manba kodi) hamda tayyorlanayotgan 1.1.1-versiyani tavsiflaydi. Birinchi tanishish oynasi va diagnostika hisobotini yuborishni alohida tasdiqlash boʻyicha bandlar faqat 1.1.1-versiya oʻrnatilgandan keyin unga tatbiq etiladi; 1.1.0-versiyada bu funksiyalar amalga oshirilmagan.

**Только добровольное тестирование / Faqat ixtiyoriy sinov.** Внешняя почта Outlook оставлена для ограниченных добровольных тест-отчётов: используйте синтетический тестовый материал и только собственные минимально необходимые сведения. Не включайте данные других людей, контакты, номера, переписки, записи разговоров или сторонние скриншоты. Даже обезличенный ZIP не исключает обработки адреса отправителя и метаданных почтовыми сервисами. Законность хранения и обработки за пределами Узбекистана, в том числе по статье 27¹ Закона № ЗРУ-547, пока не подтверждена. Если законное основание и территориальные условия не обеспечены, не отправляйте идентифицирующий материал; сохраняйте ZIP локально. / Outlook tashqi pochtasi cheklangan ixtiyoriy sinov hisobotlari uchun qoldirilgan: sunʼiy sinov maʼlumotlari va faqat oʻzingizga oid zarur minimal maʼlumotlardan foydalaning. Boshqa shaxslarning maʼlumotlari, kontaktlar, raqamlar, yozishmalar, suhbat yozuvlari yoki begonalarning skrinshotlarini qoʻshmang. Egasizlantirilgan ZIP ham pochta xizmatlari yuboruvchi manzili va metamaʼlumotlarga ishlov berishini istisno etmaydi. Oʻzbekiston tashqarisidagi saqlash va ishlov berishning, jumladan OʻRQ-547-son Qonunning 27¹-moddasiga muvofiqligi hozircha tasdiqlanmagan. Qonuniy asos va hududiy shartlar taʼminlanmagan boʻlsa, shaxsni aniqlash mumkin boʻlgan materialni yubormang; ZIP faylini mahalliy saqlang.

Русская и узбекская редакции равнозначны; соблюдаются обязательные требования законодательства Республики Узбекистан о государственном языке. / Rus va oʻzbek tilidagi tahrirlar teng kuchga ega; davlat tiliga oid Oʻzbekiston Respublikasi qonunchiligining majburiy talablariga rioya qilinadi.

**Код формы / Shakl kodi:** DP-DIAG-6. **Редакция / Tahrir:** 6 от 28.12.2026.

После официального утверждения данная версия сохраняется неизменной. Изменение объема, целей, получателя, сроков или условий оформляется новой версией. I.1 в тексте — [п. 1 Условий использования](terms.md#1-правообладатель-и-контакты).

Rasmiy tasdiqlangandan soʻng ushbu tahrir oʻzgarmaydi. Tarkib, maqsad, oluvchi, muddat yoki shartlar oʻzgarsa, yangi tahrir qoʻllanadi. I.1 — [Foydalanish shartlarining 1-bandi](terms.md#1-huquq-egasi-va-aloqa).

---

## Русский

**Форма DP-DIAG-6, редакция 6 подготовлена 28.12.2026. Добровольный тестовый отчёт.**

> «Я ознакомился с выбранным тестовым отчётом, его вложениями, целями и адресом получателя. Я добровольно разрешаю Туньяну Владиславу Артуровичу (TUNYAN VLADISLAV), контакт I.1, получить, хранить, изучить, использовать и уничтожить предоставленные мной собственные минимально необходимые сведения (адрес отправителя, метаданные письма, описание сбоя, выбранные JSON и, если я отдельно включил его, скриншот) исключительно для диагностики ошибки, ответа и исправления. В отчёте нет персональных данных других лиц; тестовые примеры синтетические. Заявленный максимальный срок хранения писем и приложений у получателя — 90 календарных дней после закрытия заявки, с досрочным уничтожением при достижении цели или по требованию закона, кроме обязательного хранения. Понимаю, что Outlook/Microsoft и мой почтовый провайдер могут обрабатывать адрес отправителя, IP, SMTP/почтовые метаданные, текст и вложения за пределами Узбекистана, даже когда ZIP не содержит персональных данных. Законность внешнего хранения и обработки по ст. 15 и 27¹ Закона № ЗРУ-547 пока не подтверждена; мое согласие не заменяет эти требования. Я могу отказаться, удалить вложение, не отправлять письмо или отозвать согласие через контакт I.1».

Канал предназначен только для добровольных ограниченных тестовых писем. Если идентифицирующие данные не могут быть законно переданы и сохранены, не отправляйте их и сохраните ZIP локально. Условие относится к отправке отчета, не к использованию программы по GNU GPLv3. Отправитель дает согласие только на собственные данные; тестовые отчеты с данными другого субъекта, включая несовершеннолетнего, не принимаются. Согласие должно выражаться дееспособным субъектом в предусмотренной законом форме. Отказ не ограничивает обычные функции.

**Краткое подтверждение в письме (только после отдельного действия пользователя):**

- RU: «Я ознакомился с формой DP-DIAG-6 (редакция 6 от 28.12.2026), добровольно разрешаю обработку моих собственных данных для диагностики и ответа. Чужих персональных данных в тест-отчёте нет».
- EN: “I have read form DP-DIAG-6 (revision 6, 28 December 2026) and voluntarily consent to the processing of my own supplied data for diagnostics and a reply. My test report contains no third-party personal data.”
- UZ: «DP-DIAG-6 shakli (6-tahrir, 28.12.2026) bilan tanishdim, oʻzim taqdim etgan shaxsga doir maʼlumotlarga diagnostika va javob maqsadida ixtiyoriy roziman. Sinov hisobotida boshqa shaxslarning maʼlumotlari yoʻq».

В опубликованной 1.1.0 такой текст не добавляется автоматически. После установки версии 1.1.1 отдельное подтверждение не отмечено заранее; почтовое приложение открывает черновик, пользователь сам проверяет и отправляет. Галочка/текст фиксирует действие, не является ЭЦП и не подтверждает правомерность трансграничного хранения. Локальное сохранение ZIP доступно без этого согласия на отправку.

---

## Oʻzbekcha

**DP-DIAG-6 shakli, 6-tahrir 28.12.2026 kuni tayyorlangan. Ixtiyoriy sinov hisoboti.**

> «Men tanlangan sinov hisoboti, ilovalari, maqsadi va oluvchi manzili bilan tanishdim. I.1-banddagi aloqa manzili boʻyicha operator TUNYAN VLADISLAV (Туньян Владислав Артурович)ga oʻzim taqdim etgan zarur minimal shaxsga doir maʼlumotlarni (yuboruvchi manzili, pochta metamaʼlumotlari, xato tavsifi, tanlangan JSON va faqat alohida qoʻshilgan skrinshot) xatoni aniqlash, javob va tuzatish maqsadlarida olish, saqlash, oʻrganish, foydalanish va yoʻq qilishga ixtiyoriy roziman. Hisobotda boshqa shaxslarning shaxsga doir maʼlumotlari yoʻq, sinov misollari sunʼiy. Oluvchida xat va ilovalarni saqlashning eʼlon qilingan eng uzoq muddati murojaat yopilgandan keyin 90 kalendar kun; maqsadga erishilganda yoki qonun talab qilganda oldinroq yoʻq qilinadi, qonuniy majburiy saqlash bundan mustasno. Outlook/Microsoft va mening pochta provayderim ZIP faylida shaxsga doir maʼlumotlar boʻlmasa ham, yuboruvchi manzili, IP, SMTP/pochta metamaʼlumotlari, matn va ilovalarga Oʻzbekiston tashqarisida ishlov berishi mumkinligini tushunaman. OʻRQ-547-son Qonunning 15 va 27¹-moddalariga muvofiqligi hozircha tasdiqlanmagan; roziligim bu talablarni almashtirmaydi. Rad etish, ilovani chiqarish, xatni yubormaslik yoki I.1-banddagi aloqa manzili orqali rozilikni chaqirib olishim mumkin».

Kanal faqat cheklangan ixtiyoriy sinov xatlari uchun moʻljallangan. Shaxsni aniqlash mumkin boʻlgan maʼlumotni qonuniy ravishda uzatish va saqlash imkoniyati boʻlmasa, yubormang, ZIP faylini mahalliy saqlang. Ushbu shart hisobot yuborishga taalluqli, GNU GPLv3 asosida dasturdan foydalanishga cheklov emas. Yuboruvchi faqat oʻz maʼlumotlariga rozilik beradi; boshqa subyekt, jumladan voyaga yetmaganlar maʼlumotlarini oʻz ichiga olgan sinov hisobotlari qabul qilinmaydi. Rozilik muomalaga layoqatli subyekt tomonidan qonunda nazarda tutilgan shaklda beriladi. Rad etish oddiy funksiyalarni cheklamaydi.

**Xatda qisqa tasdiqlash (faqat foydalanuvchining alohida harakatidan soʻng):** «DP-DIAG-6 shakli (6-tahrir, 28.12.2026) bilan tanishdim, oʻzim taqdim etgan shaxsga doir maʼlumotlarga diagnostika va javob maqsadida ixtiyoriy roziman. Sinov hisobotida boshqa shaxslarning maʼlumotlari yoʻq».

Eʼlon qilingan 1.1.0-versiyada bu matn avtomatik qoʻshilmaydi. 1.1.1-versiya oʻrnatilgach, alohida tasdiqlash oldindan belgilanmaydi; pochta ilovasi qoralama ochadi va foydalanuvchi oʻzi tekshiradi hamda yuboradi. Belgilash yoki matn harakatni qayd etadi, lekin elektron raqamli imzo emas va transchegaraviy saqlashning qonuniyligini tasdiqlamaydi. ZIP faylini mahalliy saqlash uchun ushbu yuborish roziligi talab qilinmaydi.
