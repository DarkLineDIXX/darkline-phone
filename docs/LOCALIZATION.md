# DarkLine Phone — локализация и голосовые эталоны / Localization and voice references

## Обязательное условие для новых языков

При добавлении языка необходимо выполнить обе части локализации:

1. Перевести весь пользовательский интерфейс, включая доступность, статусы, ошибки, диагностику и экран вызова. Не смешивать языки и не оставлять заглушки.
2. Добавить **отдельный естественный женский голосовой образец для локального теста шумоподавления на том же языке**. Предпочтение — настоящей человеческой речи, небольшому фрагменту узнаваемого текста из общественного достояния и записи с явно разрешённым использованием/распространением. Не использовать защищённую музыку, материал без лицензии, чужие персональные данные или имитацию голоса конкретного человека.

Аудиообразец выбирается по языку приложения и может быть переключён на другой доступный язык в настройках теста. Он нужен для локального сравнения оригинального и обработанного образца; не является звонком и не свидетельствует об изменении SIM-аудиоканала Android. Для каждой новой записи сохранить источник, чтеца, лицензию и контрольные суммы, проверить разборчивость, тишину и нормализацию, соответствие тестов и сборки. Язык нельзя считать полностью готовым, пока не проверены и интерфейс, и соответствующий голосовой образец. Не запрашивать микрофон для прослушивания встроенного образца.

## Requirement for each future locale

Each newly supported locale must have a complete translated UI and a natural female human speech reference recorded in that language for the local noise-reduction test. Prefer an openly permitted recording of recognizable public-domain literature. Source, reader, rights, and exact sample hashes must be recorded, and test reference selection must follow the current app locale while allowing an explicit language selection. Playback and software filtering remain local; the embedded audio does not demonstrate cellular call noise suppression. Test both translated surfaces and voice-reference integrity before marking the locale complete.

Дата решения владельца: 29.12.2026.
