<#
    Собирает пакет MSIX для Microsoft Store из готовой сборки приложения.

    Что делает:
      1. берёт папку, созданную задачей Gradle createDistributable;
      2. дорисовывает из icon-source.png все плитки, которые требует Store;
      3. подставляет в манифест идентификацию из msix-identity.json;
      4. упаковывает всё в .msix утилитой makeappx;
      5. по желанию подписывает самоподписанным сертификатом — только чтобы
         проверить установку на своей машине.

    Для Microsoft Store подписывать НЕ нужно: Store подписывает пакет сам.
    Зато обязательно нужны настоящие Identity и Publisher из Partner Center.

    Примеры:
      # Локальная проверка: временная идентификация + тестовая подпись
      .\make-msix.ps1 -SelfSign

      # Пакет для загрузки в Store (значения берутся из msix-identity.json)
      .\make-msix.ps1

      # То же, но идентификацию передаём прямо здесь
      .\make-msix.ps1 -IdentityName "BohdanBobok.TunerPro" `
                      -Publisher "CN=A1B2C3D4-1111-2222-3333-444455556666" `
                      -PublisherDisplay "Ваше имя издателя"
#>
param(
    [string]$IdentityName,
    [string]$Publisher,
    [string]$PublisherDisplay,

    # Версия пакета — обязательно четыре числа, последнее для Store должно быть 0.
    [string]$Version,

    # Подписать самоподписанным сертификатом для проверки установки на этой машине.
    # Заодно разрешает собрать пакет с временной идентификацией из msix-identity.json.
    [switch]$SelfSign,

    # Проверочная сборка с временной идентификацией и без подписи: никаких сертификатов.
    [switch]$Dev
)

$ErrorActionPreference = 'Stop'
# Консоль по умолчанию в кодовой странице OEM — кириллица в сообщениях превращается в кашу.
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch {}
Add-Type -AssemblyName System.Drawing

$here    = Split-Path -Parent $MyInvocation.MyCommand.Path
$root    = Split-Path -Parent $here
$srcApp  = Join-Path $root 'app\build\compose\binaries\main\app\TunerPro'
$stage   = Join-Path $here 'build\stage'
$outDir  = Join-Path $here 'build'
$iconSrc = Join-Path $here 'icon-source.png'

if (-not (Test-Path $srcApp)) {
    throw "Сборка приложения не найдена: $srcApp`nСначала выполните: gradlew :app:createDistributable"
}

# --- Утилиты Windows SDK --------------------------------------------------
# Порядок поиска: установленный Windows SDK -> уже скачанный NuGet-пакет
# Microsoft.Windows.SDK.BuildTools -> скачиваем его сами. Полный SDK ставить не нужно.

function Find-InstalledSdkTool([string]$name) {
    $bin = 'C:\Program Files (x86)\Windows Kits\10\bin'
    if (-not (Test-Path $bin)) { return $null }
    Get-ChildItem $bin -Directory |
        Where-Object { $_.Name -match '^10\.' } |
        Sort-Object Name -Descending |
        ForEach-Object { Join-Path $_.FullName "x64\$name" } |
        Where-Object { Test-Path $_ } |
        Select-Object -First 1
}

function Get-SdkTools {
    $tools = @{}
    foreach ($n in 'makeappx.exe', 'makepri.exe', 'signtool.exe') {
        $tools[$n] = Find-InstalledSdkTool $n
    }
    if ($tools['makeappx.exe'] -and $tools['makepri.exe']) { return $tools }

    $sdkDir = Join-Path $root 'build\sdktools'
    $extracted = Join-Path $sdkDir 'extracted'
    if (-not (Test-Path (Join-Path $extracted 'bin'))) {
        Write-Host 'Windows SDK не установлен — качаю Microsoft.Windows.SDK.BuildTools из NuGet...'
        New-Item -ItemType Directory -Force -Path $sdkDir | Out-Null
        # Расширение .zip обязательно: Expand-Archive в PowerShell 5.1 не берёт .nupkg.
        $nupkg = Join-Path $sdkDir 'sdk.zip'
        Invoke-WebRequest -UseBasicParsing `
            -Uri 'https://www.nuget.org/api/v2/package/Microsoft.Windows.SDK.BuildTools' `
            -OutFile $nupkg
        Expand-Archive -Path $nupkg -DestinationPath $extracted -Force
    }
    foreach ($n in 'makeappx.exe', 'makepri.exe', 'signtool.exe') {
        $found = Get-ChildItem $extracted -Filter $n -Recurse -ErrorAction SilentlyContinue |
            Where-Object { $_.FullName -like '*\x64\*' } | Select-Object -First 1
        if ($found) { $tools[$n] = $found.FullName }
    }
    return $tools
}

$sdk      = Get-SdkTools
$makeappx = $sdk['makeappx.exe']
$makepri  = $sdk['makepri.exe']
if (-not $makeappx -or -not $makepri) {
    throw 'Не удалось найти makeappx.exe / makepri.exe. Поставьте Windows SDK: winget install Microsoft.WindowsSDK.10.0.26100'
}

# --- Идентификация --------------------------------------------------------
$idFile = Join-Path $here 'msix-identity.json'
$id = [IO.File]::ReadAllText($idFile, [Text.Encoding]::UTF8) | ConvertFrom-Json

if ($IdentityName)    { $id.identityName = $IdentityName }
if ($Publisher)       { $id.publisher = $Publisher }
if ($PublisherDisplay){ $id.publisherDisplayName = $PublisherDisplay }
if ($Version)         { $id.version = $Version }

# Временная идентификация: только чтобы собрать и поставить пакет у себя.
$devIdentity = @{
    identityName         = 'TunerProDev.TunerPro'
    publisher            = 'CN=TunerProDev'
    publisherDisplayName = 'Tuner Pro Dev'
}
foreach ($f in 'identityName', 'publisher', 'publisherDisplayName') {
    if ($id.$f -match '__FILL_ME__') {
        if (-not $SelfSign -and -not $Dev) {
            throw "msix-identity.json: поле '$f' всё ещё заглушка. Скопируйте настоящее значение из Partner Center (или соберите локальный пакет ключом -SelfSign)."
        }
        $id.$f = $devIdentity[$f]
    }
}
if ($id.version -notmatch '^\d+\.\d+\.\d+\.\d+$') {
    throw "version должна состоять из четырёх чисел, например 1.0.0.0 (сейчас: $($id.version))"
}
if ($id.version -notmatch '\.0$') {
    Write-Warning "Store требует, чтобы последнее число версии было 0 (сейчас: $($id.version))."
}

$isTemporaryIdentity = $id.identityName -like 'TunerProDev*' -or $id.publisher -like 'CN=TunerProDev*'
if ($isTemporaryIdentity -and -not $SelfSign) {
    Write-Warning 'В msix-identity.json временная идентификация для локальных проверок.'
    Write-Warning 'Store такой пакет отклонит — подставьте значения из Partner Center.'
}

# --- Раскладка файлов -----------------------------------------------------
Write-Host 'Готовлю каталог пакета...'
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stage | Out-Null
Copy-Item "$srcApp\*" $stage -Recurse

# --- Плитки Store ---------------------------------------------------------
# Store проверяет наличие логотипов заявленных размеров; варианты scale-* и
# targetsize-* нужны, чтобы иконка не мылилась на разных масштабах экрана.
$assets = Join-Path $stage 'Assets'
New-Item -ItemType Directory -Force -Path $assets | Out-Null
$img = [System.Drawing.Image]::FromFile($iconSrc)

function Save-Square([string]$name, [int]$size) {
    $bmp = New-Object System.Drawing.Bitmap($size, $size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.Clear([System.Drawing.Color]::Transparent)
    $g.DrawImage($script:img, (New-Object System.Drawing.Rectangle(0, 0, $size, $size)))
    $g.Dispose()
    $bmp.Save((Join-Path $script:assets $name), [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
}

# Логотип на холсте заданного размера — для широкой плитки и экрана запуска.
function Save-Canvas([string]$name, [int]$w, [int]$h, [double]$fill) {
    $bmp = New-Object System.Drawing.Bitmap($w, $h, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.Clear([System.Drawing.Color]::Transparent)
    $side = [int]([Math]::Min($w, $h) * $fill)
    $g.DrawImage($script:img, (New-Object System.Drawing.Rectangle([int](($w - $side) / 2), [int](($h - $side) / 2), $side, $side)))
    $g.Dispose()
    $bmp.Save((Join-Path $script:assets $name), [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
}

# Базовые размеры из манифеста
$base = @{ 'StoreLogo' = 50; 'Square44x44Logo' = 44; 'Square71x71Logo' = 71;
           'Square150x150Logo' = 150; 'Square310x310Logo' = 310 }
foreach ($b in $base.GetEnumerator()) { Save-Square "$($b.Key).png" $b.Value }

# Варианты под масштаб экрана 100–400 %
foreach ($n in 'StoreLogo', 'Square44x44Logo', 'Square150x150Logo') {
    foreach ($scale in 100, 125, 150, 200, 400) {
        Save-Square "$n.scale-$scale.png" ([int][Math]::Round($base[$n] * $scale / 100.0))
    }
}
# Значки списка приложений и панели задач
foreach ($t in 16, 24, 32, 48, 256) { Save-Square "Square44x44Logo.targetsize-$t.png" $t }

Save-Canvas 'Wide310x150Logo.png' 310 150 1.0
Save-Canvas 'SplashScreen.png' 620 300 0.8
$img.Dispose()

# --- Осиротевшая таблица сертификатов --------------------------------------
#
# jpackage делает лаунчер из заготовки, лежащей в JDK, — а она подписана (у Adoptium
# это Eclipse.org Foundation). Дописав в неё иконку и название приложения, jpackage
# оставляет в заголовке PE ненулевую таблицу сертификатов, которая указывает на уже
# недействительную подпись: та оказывается в середине файла, хотя подпись Authenticode
# обязана лежать в самом конце.
#
# Windows такой файл считает неподписанным и запускает как ни в чём не бывало, а
# signtool видит ненулевую таблицу и падает: SignedCode::Sign returned error: 0x800700C1.
# Ровно на этом спотыкается служба подписи Microsoft Store — отправка проваливается на
# «предварительной обработке» уже после того, как пакет успешно прошёл проверку.
#
# Лечится обнулением записи о таблице сертификатов: загрузчик Windows её не читает,
# а подпись и без того недействительна — убирается только повисший указатель.

function Clear-OrphanSignature([System.IO.FileInfo]$file) {
    # Файлы с настоящей подписью не трогаем: у них всё согласовано.
    if ((Get-AuthenticodeSignature -LiteralPath $file.FullName).Status -eq 'Valid') { return $false }

    $bytes = [System.IO.File]::ReadAllBytes($file.FullName)
    if ($bytes.Length -lt 0x40) { return $false }
    if ($bytes[0] -ne 0x4D -or $bytes[1] -ne 0x5A) { return $false }      # MZ

    $peOff = [BitConverter]::ToInt32($bytes, 0x3C)
    if ($peOff -le 0 -or $peOff + 0x78 -gt $bytes.Length) { return $false }
    if ([BitConverter]::ToUInt32($bytes, $peOff) -ne 0x00004550) { return $false }  # PE\0\0

    # Каталоги начинаются по-разному у PE32 и PE32+.
    $magic = [BitConverter]::ToUInt16($bytes, $peOff + 24)
    $ddOff = $peOff + 24 + $(if ($magic -eq 0x20B) { 112 } else { 96 })
    $certOff = $ddOff + 4 * 8          # каталог №4 — таблица сертификатов
    if ($certOff + 8 -gt $bytes.Length) { return $false }

    $offset = [BitConverter]::ToUInt32($bytes, $certOff)
    $size   = [BitConverter]::ToUInt32($bytes, $certOff + 4)
    if ($offset -eq 0 -and $size -eq 0) { return $false }

    for ($i = 0; $i -lt 8; $i++) { $bytes[$certOff + $i] = 0 }
    if ($file.IsReadOnly) { $file.IsReadOnly = $false }     # копии из JDK приходят только для чтения
    [System.IO.File]::WriteAllBytes($file.FullName, $bytes)
    Write-Host ("  очищена подпись-сирота: {0} (была на {1}, {2} б)" -f $file.Name, $offset, $size)
    return $true
}

Write-Host 'Проверяю подписи бинарных файлов…'
$patched = 0
Get-ChildItem -LiteralPath $stage -Recurse -File |
    Where-Object { $_.Extension -in '.exe', '.dll' } |
    ForEach-Object { if (Clear-OrphanSignature $_) { $patched++ } }
Write-Host "Исправлено файлов: $patched"

# --- Манифест -------------------------------------------------------------
$manifest = [IO.File]::ReadAllText((Join-Path $here 'msix\AppxManifest.xml'), [Text.Encoding]::UTF8)
$manifest = $manifest.Replace('__IDENTITY_NAME__', $id.identityName)
$manifest = $manifest.Replace('__PUBLISHER__', $id.publisher)
$manifest = $manifest.Replace('__PUBLISHER_DISPLAY_NAME__', $id.publisherDisplayName)
$manifest = $manifest.Replace('__VERSION__', $id.version)
# Без BOM: makeappx на манифесте с отметкой порядка байтов спотыкается.
[IO.File]::WriteAllText((Join-Path $stage 'AppxManifest.xml'), $manifest, (New-Object Text.UTF8Encoding($false)))

# --- Индекс ресурсов ------------------------------------------------------
# Те же языки, что в <Resources> манифеста: под каждый объявленный язык Partner Center
# требует отдельное описание в Store. На выбор языка внутри приложения это не влияет.
$languages = 'en-US', 'ru-RU'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
Push-Location $stage
try {
    $cfg = Join-Path $outDir 'priconfig.xml'
    if (Test-Path $cfg) { Remove-Item $cfg -Force }
    & $makepri createconfig /cf $cfg /dq ($languages -join '_') /o | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "makepri createconfig завершился с кодом $LASTEXITCODE" }
    & $makepri new /pr $stage /cf $cfg /of (Join-Path $stage 'resources.pri') /o | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "makepri new завершился с кодом $LASTEXITCODE" }
} finally { Pop-Location }

# --- Упаковка -------------------------------------------------------------
# Пакет с временной идентификацией называется иначе, чтобы его нельзя было
# случайно загрузить в Store вместо настоящего.
$suffix = if ($isTemporaryIdentity) { '-dev' } else { '' }
$msix = Join-Path $outDir "TunerPro-$($id.version)$suffix.msix"
if (Test-Path $msix) { Remove-Item $msix -Force }
& $makeappx pack /d $stage /p $msix /o | Out-Host
if ($LASTEXITCODE -ne 0) { throw "makeappx pack завершился с кодом $LASTEXITCODE" }

# Пакеты прошлых версий убираем сразу: каждый весит под 50 МБ, а главное — в папке
# должен лежать ровно один файл, чтобы в Partner Center не загрузить старый по ошибке.
Get-ChildItem $outDir -Filter 'TunerPro-*.msix' |
    Where-Object { $_.FullName -ne $msix } |
    ForEach-Object {
        Remove-Item $_.FullName -Force
        Write-Host "Удалена прошлая сборка: $($_.Name)"
    }

$sizeMb = [Math]::Round((Get-Item $msix).Length / 1MB, 1)
Write-Host ''
Write-Host "Готово: $msix ($sizeMb МБ)"

# --- Подпись для локальной проверки ---------------------------------------
if ($SelfSign) {
    $signtool = $sdk['signtool.exe']
    if (-not $signtool) { throw 'signtool.exe не найден' }

    # Субъект сертификата обязан совпадать с Publisher в манифесте.
    $cert = Get-ChildItem Cert:\CurrentUser\My | Where-Object { $_.Subject -eq $id.publisher } | Select-Object -First 1
    if (-not $cert) {
        Write-Host "Создаю самоподписанный сертификат $($id.publisher)..."
        $cert = New-SelfSignedCertificate -Type Custom -Subject $id.publisher `
            -KeyUsage DigitalSignature -CertStoreLocation 'Cert:\CurrentUser\My' `
            -TextExtension @('2.5.29.37={text}1.3.6.1.5.5.7.3.3', '2.5.29.19={text}') `
            -NotAfter (Get-Date).AddYears(3)
    }

    $pfx = Join-Path $outDir 'dev-cert.pfx'
    $cer = Join-Path $outDir 'dev-cert.cer'
    $pwd = ConvertTo-SecureString -String 'tunerpro-dev' -Force -AsPlainText
    Export-PfxCertificate -Cert $cert -FilePath $pfx -Password $pwd | Out-Null
    Export-Certificate -Cert $cert -FilePath $cer | Out-Null

    & $signtool sign /fd SHA256 /f $pfx /p 'tunerpro-dev' $msix
    if ($LASTEXITCODE -ne 0) {
        Write-Host ''
        Write-Host "Подписать не удалось (код $LASTEXITCODE)." -ForegroundColor Yellow
        Write-Host 'Обычная причина: signtool из NuGet-пакета подписывает MSIX только если его'
        Write-Host 'SIP-библиотеки зарегистрированы в системе — это делает полный установщик SDK.'
        Write-Host ''
        Write-Host 'Публикации это не мешает: пакет для Store подписывать не нужно.'
        Write-Host 'Проверить локально можно и без подписи:'
        Write-Host '  1. Параметры -> Система -> Для разработчиков -> режим разработчика'
        Write-Host "  2. Add-AppxPackage -Register `"$stage\AppxManifest.xml`""
    } else {
        Write-Host ''
        Write-Host 'Пакет подписан тестовым сертификатом. Чтобы поставить его на этой машине,'
        Write-Host 'сертификат нужно один раз добавить в доверенные корневые (нужны права администратора):'
        Write-Host "  Import-Certificate -FilePath `"$cer`" -CertStoreLocation Cert:\LocalMachine\Root"
        Write-Host "  Add-AppxPackage `"$msix`""
    }
} elseif ($isTemporaryIdentity) {
    Write-Host 'Это проверочный пакет: в Partner Center его не загружают.'
} else {
    Write-Host 'Загрузите этот файл в Partner Center — подпись Store поставит сам.'
}
