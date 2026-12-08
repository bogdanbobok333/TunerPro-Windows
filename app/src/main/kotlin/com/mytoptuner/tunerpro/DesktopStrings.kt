package com.mytoptuner.tunerpro

import java.util.Locale

/**
 * Строки, которых не было в Android-версии: там «Старт/Стоп» были только по-русски,
 * а сообщения о микрофоне заменял системный запрос разрешения.
 */
data class DesktopStrings(
    val start: String,
    val stop: String,
    /** Звука с микрофона нет: доступ запрещён в параметрах Windows. */
    val micBlocked: String,
    /** Микрофон не найден или занят. */
    val micMissing: String,
    val openSettings: String,
    val retry: String,
    val version: String,
)

fun desktopStrings(lang: AppLanguage): DesktopStrings = when (lang) {
    AppLanguage.RU -> DesktopStrings("Старт", "Стоп",
        "С микрофона не приходит звук. Разрешите классическим приложениям доступ к микрофону в параметрах Windows.",
        "Микрофон не найден или занят другой программой. Подключите микрофон и нажмите «Повторить».",
        "Параметры", "Повторить", "Версия")
    AppLanguage.EN -> DesktopStrings("Start", "Stop",
        "No sound is coming from the microphone. Allow desktop apps to access the microphone in Windows Settings.",
        "No microphone found, or it is busy in another program. Connect a microphone and press Retry.",
        "Settings", "Retry", "Version")
    AppLanguage.UK -> DesktopStrings("Старт", "Стоп",
        "З мікрофона не надходить звук. Дозвольте класичним програмам доступ до мікрофона в параметрах Windows.",
        "Мікрофон не знайдено або він зайнятий іншою програмою. Підключіть мікрофон і натисніть «Повторити».",
        "Параметри", "Повторити", "Версія")
    AppLanguage.DE -> DesktopStrings("Start", "Stopp",
        "Vom Mikrofon kommt kein Ton. Erlauben Sie Desktop-Apps den Mikrofonzugriff in den Windows-Einstellungen.",
        "Kein Mikrofon gefunden oder es wird von einem anderen Programm verwendet. Mikrofon anschließen und „Erneut“ drücken.",
        "Einstellungen", "Erneut", "Version")
    AppLanguage.FR -> DesktopStrings("Démarrer", "Arrêter",
        "Aucun son ne provient du micro. Autorisez les applications de bureau à utiliser le micro dans les Paramètres Windows.",
        "Aucun micro trouvé, ou il est utilisé par un autre programme. Branchez un micro puis appuyez sur Réessayer.",
        "Paramètres", "Réessayer", "Version")
    AppLanguage.ES -> DesktopStrings("Iniciar", "Detener",
        "No llega sonido del micrófono. Permite que las aplicaciones de escritorio usen el micrófono en Configuración de Windows.",
        "No se encontró ningún micrófono o lo usa otro programa. Conecta un micrófono y pulsa Reintentar.",
        "Configuración", "Reintentar", "Versión")
    AppLanguage.PT -> DesktopStrings("Iniciar", "Parar",
        "Não chega som do microfone. Permita que as aplicações de ambiente de trabalho usem o microfone nas Definições do Windows.",
        "Nenhum microfone encontrado ou está ocupado por outro programa. Ligue um microfone e prima Tentar novamente.",
        "Definições", "Tentar novamente", "Versão")
    AppLanguage.PL -> DesktopStrings("Start", "Stop",
        "Z mikrofonu nie dociera dźwięk. Zezwól aplikacjom klasycznym na dostęp do mikrofonu w Ustawieniach systemu Windows.",
        "Nie znaleziono mikrofonu lub używa go inny program. Podłącz mikrofon i naciśnij „Ponów”.",
        "Ustawienia", "Ponów", "Wersja")
    AppLanguage.CS -> DesktopStrings("Start", "Stop",
        "Z mikrofonu nepřichází zvuk. Povolte klasickým aplikacím přístup k mikrofonu v Nastavení Windows.",
        "Mikrofon nebyl nalezen nebo ho používá jiný program. Připojte mikrofon a stiskněte Zkusit znovu.",
        "Nastavení", "Zkusit znovu", "Verze")
    AppLanguage.AR -> DesktopStrings("ابدأ", "إيقاف",
        "لا يصل صوت من الميكروفون. اسمح لتطبيقات سطح المكتب بالوصول إلى الميكروفون من إعدادات Windows.",
        "لم يتم العثور على ميكروفون أو أنه مشغول ببرنامج آخر. وصّل ميكروفونًا ثم اضغط إعادة المحاولة.",
        "الإعدادات", "إعادة المحاولة", "الإصدار")
    AppLanguage.ZH -> DesktopStrings("开始", "停止",
        "麦克风没有声音。请在 Windows 设置中允许桌面应用访问麦克风。",
        "未找到麦克风，或麦克风正被其他程序占用。请连接麦克风后点击“重试”。",
        "设置", "重试", "版本")
    AppLanguage.JA -> DesktopStrings("スタート", "ストップ",
        "マイクから音が届きません。Windows の設定でデスクトップ アプリにマイクへのアクセスを許可してください。",
        "マイクが見つからないか、別のプログラムが使用中です。マイクを接続して「再試行」を押してください。",
        "設定", "再試行", "バージョン")
    AppLanguage.IT -> DesktopStrings("Avvia", "Ferma",
        "Dal microfono non arriva alcun suono. Consenti alle app desktop di usare il microfono nelle Impostazioni di Windows.",
        "Nessun microfono trovato o è usato da un altro programma. Collega un microfono e premi Riprova.",
        "Impostazioni", "Riprova", "Versione")
    AppLanguage.EL -> DesktopStrings("Έναρξη", "Διακοπή",
        "Δεν έρχεται ήχος από το μικρόφωνο. Επιτρέψτε στις εφαρμογές επιφάνειας εργασίας την πρόσβαση στο μικρόφωνο στις Ρυθμίσεις των Windows.",
        "Δεν βρέθηκε μικρόφωνο ή χρησιμοποιείται από άλλο πρόγραμμα. Συνδέστε μικρόφωνο και πατήστε Επανάληψη.",
        "Ρυθμίσεις", "Επανάληψη", "Έκδοση")
    AppLanguage.NO -> DesktopStrings("Start", "Stopp",
        "Det kommer ingen lyd fra mikrofonen. Gi skrivebordsapper tilgang til mikrofonen i Windows-innstillingene.",
        "Fant ingen mikrofon, eller den brukes av et annet program. Koble til en mikrofon og trykk Prøv igjen.",
        "Innstillinger", "Prøv igjen", "Versjon")
    AppLanguage.SV -> DesktopStrings("Starta", "Stoppa",
        "Inget ljud kommer från mikrofonen. Ge skrivbordsappar åtkomst till mikrofonen i Windows-inställningarna.",
        "Ingen mikrofon hittades, eller så används den av ett annat program. Anslut en mikrofon och tryck på Försök igen.",
        "Inställningar", "Försök igen", "Version")
    AppLanguage.RO -> DesktopStrings("Pornește", "Oprește",
        "Nu vine sunet de la microfon. Permiteți aplicațiilor desktop accesul la microfon din Setările Windows.",
        "Nu s-a găsit niciun microfon sau este folosit de alt program. Conectați un microfon și apăsați Reîncearcă.",
        "Setări", "Reîncearcă", "Versiune")
    AppLanguage.HI -> DesktopStrings("शुरू", "रोकें",
        "माइक्रोफ़ोन से आवाज़ नहीं आ रही है। Windows सेटिंग्स में डेस्कटॉप ऐप्स को माइक्रोफ़ोन की अनुमति दें।",
        "माइक्रोफ़ोन नहीं मिला या कोई दूसरा प्रोग्राम उसका उपयोग कर रहा है। माइक्रोफ़ोन जोड़ें और फिर से कोशिश करें दबाएँ।",
        "सेटिंग्स", "फिर से कोशिश करें", "संस्करण")
    AppLanguage.TR -> DesktopStrings("Başlat", "Durdur",
        "Mikrofondan ses gelmiyor. Windows Ayarları'nda masaüstü uygulamalarının mikrofona erişmesine izin verin.",
        "Mikrofon bulunamadı veya başka bir program kullanıyor. Bir mikrofon bağlayıp Yeniden dene'ye basın.",
        "Ayarlar", "Yeniden dene", "Sürüm")
    AppLanguage.ID -> DesktopStrings("Mulai", "Berhenti",
        "Tidak ada suara dari mikrofon. Izinkan aplikasi desktop mengakses mikrofon di Pengaturan Windows.",
        "Mikrofon tidak ditemukan atau sedang dipakai program lain. Sambungkan mikrofon lalu tekan Coba lagi.",
        "Pengaturan", "Coba lagi", "Versi")
}

/** Код языка ISO 639-1: имена элементов AppLanguage совпадают с кодами. */
val AppLanguage.code: String get() = name.lowercase()

/** Язык при первом запуске — язык Windows, если он переведён, иначе английский. */
fun languageFromSystem(): AppLanguage {
    val system = when (val l = Locale.getDefault().language) {
        "nb", "nn" -> "no"
        "in" -> "id"
        else -> l
    }
    return AppLanguage.entries.firstOrNull { it.code == system } ?: AppLanguage.EN
}

/**
 * Адрес открытого исходного кода. Приложение использует TarsosDSP (GPL-3.0), поэтому
 * код всего приложения открыт под той же лицензией, а ссылка видна в настройках.
 */
const val SOURCE_CODE_URL = "https://github.com/bogdanbobok333/TunerPro-Windows"

/** Подпись ссылки на исходный код в настройках. */
fun sourceCodeLabel(lang: AppLanguage): String = when (lang) {
    AppLanguage.RU -> "Исходный код"
    AppLanguage.EN -> "Source code"
    AppLanguage.UK -> "Вихідний код"
    AppLanguage.DE -> "Quellcode"
    AppLanguage.FR -> "Code source"
    AppLanguage.ES -> "Código fuente"
    AppLanguage.PT -> "Código-fonte"
    AppLanguage.PL -> "Kod źródłowy"
    AppLanguage.CS -> "Zdrojový kód"
    AppLanguage.AR -> "الشيفرة المصدرية"
    AppLanguage.ZH -> "源代码"
    AppLanguage.JA -> "ソースコード"
    AppLanguage.IT -> "Codice sorgente"
    AppLanguage.EL -> "Πηγαίος κώδικας"
    AppLanguage.NO -> "Kildekode"
    AppLanguage.SV -> "Källkod"
    AppLanguage.RO -> "Cod sursă"
    AppLanguage.HI -> "सोर्स कोड"
    AppLanguage.TR -> "Kaynak kodu"
    AppLanguage.ID -> "Kode sumber"
}
