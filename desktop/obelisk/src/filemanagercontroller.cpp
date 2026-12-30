#include "filemanagercontroller.h"
#include "towerserver.h"

#include <QFileDialog>
#include <QFile>
#include <QDesktopServices>
#include <QUrl>
#include <QDir>
#include <QFileInfo>
#include <QStandardPaths>
#include <QStringConverter>

namespace {
const QSet<QString> kTextExtensions = {
    "txt", "md", "json", "xml", "yaml", "yml", "csv", "log", "kt", "dart", "java",
    "py", "js", "ts", "html", "css", "c", "cpp", "h", "hpp", "gradle", "properties",
    "ini", "conf", "sh", "bat", "rs", "go", "rb", "php", "sql", "toml",
};
const QSet<QString> kImageExtensions = {"jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif"};
}

FileManagerController::FileManagerController(TowerServer *server, QObject *parent)
    : QObject(parent)
    , m_server(server)
    , m_model(new FileEntryModel(this))
    , m_toastTimer(new QTimer(this))
{
    m_toastTimer->setSingleShot(true);
    m_toastTimer->setInterval(4500);
    connect(m_toastTimer, &QTimer::timeout, this, &FileManagerController::dismissTransferToast);

    connect(m_server, &TowerServer::dirListingReceived, this, &FileManagerController::onDirListingReceived);
    connect(m_server, &TowerServer::fileProgress, this, &FileManagerController::onFileProgress);
    connect(m_server, &TowerServer::fileDataReceived, this, &FileManagerController::onFileDataReceived);
    connect(m_server, &TowerServer::fileTransferComplete, this, &FileManagerController::onFileTransferComplete);
    connect(m_server, &TowerServer::thumbnailReceived, this, &FileManagerController::onThumbnailReceived);
    connect(m_server, &TowerServer::incomingPushProgress, this, &FileManagerController::onIncomingPushProgress);
    connect(m_server, &TowerServer::tcpPushFinished, this, &FileManagerController::onTcpPushFinished);
    connect(m_server, &TowerServer::uploadProgress, this, &FileManagerController::onUploadProgress);
    connect(m_server, &TowerServer::uploadFinished, this, &FileManagerController::onUploadFinished);
    connect(m_server, &TowerServer::errorOccurred, this, &FileManagerController::onErrorOccurred);
    connect(m_server, &TowerServer::statusChanged, this, [this] {
        if (!m_server->isBound()) {
            m_uploadQueue.clear();
            m_uploadBatchIndex = 0;
            m_uploadBatchTotal = 0;
            m_incomingBatchIndex = 1;
            m_incomingBatchTotal = 1;
            m_incomingBatchSavedCount = 0;
            if (m_uploading || m_uploadProgress != 0.0) {
                m_uploading = false;
                m_uploadProgress = 0.0;
                emit uploadStateChanged();
            }
            if (m_transferActive) {
                setTransferState(false, false, QString(), 0.0, 1, 1);
            }
        }
    });
}

void FileManagerController::start()
{
    navigate(QString());
}

void FileManagerController::navigate(const QString &path)
{
    setLoading(true);
    setStatusMessage(QString());
    m_server->listDir(path);
}

void FileManagerController::goUp()
{
    if (m_currentPath.isEmpty())
        return;
    QStringList segments = m_currentPath.split('/', Qt::SkipEmptyParts);
    if (segments.isEmpty())
        return;
    segments.removeLast();
    navigate(QLatin1Char('/') + segments.join('/'));
}

void FileManagerController::refresh()
{
    navigate(m_currentPath);
}

QString FileManagerController::fullPathFor(const QString &name) const
{
    return m_currentPath.endsWith('/') ? m_currentPath + name : m_currentPath + QLatin1Char('/') + name;
}

void FileManagerController::openRow(int row)
{
    const QString name = m_model->nameAt(row);
    if (name.isEmpty())
        return;
    if (m_model->isDirAt(row)) {
        navigate(fullPathFor(name));
    } else {
        preview(fullPathFor(name), name);
    }
}

void FileManagerController::preview(const QString &fullPath, const QString &name)
{
    m_pendingPreviewPath = fullPath;
    setStatusMessage(QStringLiteral("Fetching \"%1\" to preview\u2026").arg(name));
    m_server->getFile(fullPath);
}

void FileManagerController::downloadRow(int row)
{
    const QString name = m_model->nameAt(row);
    if (name.isEmpty() || m_model->isDirAt(row))
        return;
    m_pendingDownloadPath = fullPathFor(name);
    setStatusMessage(QStringLiteral("Requesting \"%1\" from the phone\u2026").arg(name));
    m_server->getFile(m_pendingDownloadPath);
}

void FileManagerController::requestThumbnailIfNeeded(int row)
{
    if (m_model->isDirAt(row))
        return;
    const QString name = m_model->nameAt(row);
    if (name.isEmpty() || !kImageExtensions.contains(extensionOf(name)))
        return;
    const QString path = fullPathFor(name);
    if (m_requestedThumbnails.contains(path))
        return;
    m_requestedThumbnails.insert(path);
    m_server->getThumbnail(path);
}

void FileManagerController::pickAndUploadFile()
{
    if (!m_server->isBound()) {
        setStatusMessage(QStringLiteral("Connect a phone first to send files."));
        return;
    }
    auto *dialog = new QFileDialog(nullptr, QStringLiteral("Send file to phone"));
    dialog->setAcceptMode(QFileDialog::AcceptOpen);
    dialog->setFileMode(QFileDialog::ExistingFiles);
    dialog->setOption(QFileDialog::DontUseNativeDialog, true);
    dialog->setAttribute(Qt::WA_DeleteOnClose);

    connect(dialog, &QFileDialog::filesSelected, this, [this](const QStringList &files) {
        uploadLocalPaths(files);
    });
    dialog->open();
}

void FileManagerController::uploadUrls(const QList<QUrl> &urls)
{
    QStringList paths;
    for (const QUrl &url : urls) {
        if (url.isLocalFile()) {
            const QString local = url.toLocalFile();
            if (QFileInfo(local).isFile())
                paths.append(local);
        }
    }
    uploadLocalPaths(paths);
}

void FileManagerController::uploadLocalPaths(const QStringList &paths)
{
    if (paths.isEmpty())
        return;
    if (!m_server->isBound()) {
        setStatusMessage(QStringLiteral("Connect a phone first to send files."));
        return;
    }
    if (!m_uploading) {
        m_uploadBatchIndex = 0;
        m_uploadBatchTotal = paths.size();
    } else {
        m_uploadBatchTotal += paths.size();
    }
    m_uploadQueue.append(paths);
    if (!m_uploading)
        startNextUpload();
}

void FileManagerController::startNextUpload()
{
    if (m_uploadQueue.isEmpty()) {
        m_uploading = false;
        m_uploadProgress = 0.0;
        emit uploadStateChanged();
        setTransferState(false, true, QString(), 0.0, 1, 1);
        return;
    }
    const QString nextPath = m_uploadQueue.takeFirst();
    m_uploadBatchIndex += 1;
    m_uploading = true;
    m_uploadProgress = 0.0;
    emit uploadStateChanged();
    setTransferState(true, true, QFileInfo(nextPath).fileName(), 0.0, m_uploadBatchIndex, qMax(1, m_uploadBatchTotal));
    m_server->uploadFile(nextPath, m_currentPath, m_uploadBatchIndex, qMax(1, m_uploadBatchTotal));
}

void FileManagerController::openDownloadsFolder()
{
    QString dir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation);
    if (dir.isEmpty())
        dir = QDir::homePath();
    QDir().mkpath(dir);
    QDesktopServices::openUrl(QUrl::fromLocalFile(dir));
}

void FileManagerController::dismissTransferToast()
{
    m_toastTimer->stop();
    if (!m_transferToastText.isEmpty() || m_transferToastCanOpenDownloads) {
        m_transferToastText.clear();
        m_transferToastCanOpenDownloads = false;
        emit transferToastChanged();
    }
}

void FileManagerController::setTransferState(bool active, bool outgoing, const QString &fileName, double progress, int index, int total, double bytesPerSec)
{
    m_transferActive = active;
    m_transferOutgoing = outgoing;
    m_transferFileName = fileName;
    m_transferProgress = progress;
    m_transferSpeedText = active ? formatSpeed(bytesPerSec) : QString();
    m_transferIndex = index;
    m_transferTotal = total;
    emit transferStateChanged();
}

void FileManagerController::showTransferToast(const QString &text, bool canOpenDownloads)
{
    m_transferToastText = text;
    m_transferToastCanOpenDownloads = canOpenDownloads;
    emit transferToastChanged();
    m_toastTimer->start();
}

QString FileManagerController::uniqueDownloadPath(const QString &name) const
{
    return TowerServer::uniqueDownloadPath(name);
}

QString FileManagerController::extensionOf(const QString &name)
{
    const int dot = name.lastIndexOf('.');
    return dot >= 0 ? name.mid(dot + 1).toLower() : QString();
}

QString FileManagerController::formatSize(qint64 bytes)
{
    if (bytes <= 0)
        return QString();
    static const char *units[] = {"B", "KB", "MB", "GB"};
    double size = static_cast<double>(bytes);
    int unit = 0;
    while (size >= 1024.0 && unit < 3) {
        size /= 1024.0;
        ++unit;
    }
    return QStringLiteral("%1 %2").arg(size, 0, 'f', 1).arg(units[unit]);
}

QString FileManagerController::formatSpeed(double bytesPerSec)
{
    if (bytesPerSec >= 1024.0 * 1024.0)
        return QStringLiteral("%1 MB/s").arg(bytesPerSec / (1024.0 * 1024.0), 0, 'f', 1);
    if (bytesPerSec >= 1024.0)
        return QStringLiteral("%1 KB/s").arg(bytesPerSec / 1024.0, 0, 'f', 0);
    return QString();
}

void FileManagerController::onDirListingReceived(const QString &path, const QVariantList &entries)
{
    QVector<FileEntryModel::Entry> rows;
    rows.reserve(entries.size());
    for (const QVariant &v : entries) {
        const QVariantMap m = v.toMap();
        FileEntryModel::Entry e;
        e.name = m.value("name").toString();
        e.isDir = m.value("isDir").toBool();
        e.size = m.value("size").toLongLong();
        e.modified = m.value("modified").toLongLong();
        rows.append(e);
    }
    m_currentPath = path;
    emit currentPathChanged();
    m_model->setEntries(rows);
    setLoading(false);
}

void FileManagerController::onFileProgress(const QString &path, qint64 received, qint64 total, double bytesPerSec)
{
    if (path != m_pendingDownloadPath && path != m_pendingPreviewPath)
        return;
    const int pct = total > 0 ? static_cast<int>((received * 100) / total) : 0;
    const double mb = total / (1024.0 * 1024.0);
    const QString speed = formatSpeed(bytesPerSec);
    if (speed.isEmpty()) {
        setStatusMessage(QStringLiteral("Receiving\u2026 %1% of %2 MB").arg(pct).arg(mb, 0, 'f', 1));
    } else {
        setStatusMessage(QStringLiteral("Receiving\u2026 %1% of %2 MB \u00B7 %3").arg(pct).arg(mb, 0, 'f', 1).arg(speed));
    }
}

void FileManagerController::onFileTransferComplete(const QString &path, const QString &name, qint64, const QString &tempFilePath)
{
    if (path == m_pendingPreviewPath) {
        m_pendingPreviewPath.clear();
        setStatusMessage(QString());
        showPreviewForFile(name, tempFilePath);
        return;
    }

    if (path != m_pendingDownloadPath) {
        QFile::remove(tempFilePath);
        return;
    }
    m_pendingDownloadPath.clear();

    auto *dialog = new QFileDialog(nullptr, QStringLiteral("Save file from the obelisk"));
    dialog->setObjectName(QStringLiteral("downloadSaveDialog"));
    dialog->setAcceptMode(QFileDialog::AcceptSave);
    dialog->setFileMode(QFileDialog::AnyFile);
    dialog->setOption(QFileDialog::DontUseNativeDialog, true);
    dialog->selectFile(name);
    dialog->setAttribute(Qt::WA_DeleteOnClose);

    connect(dialog, &QFileDialog::fileSelected, this, [this, name, tempFilePath](const QString &savePath) {
        if (savePath.isEmpty()) {
            QFile::remove(tempFilePath);
            return;
        }
        if (QFile::exists(savePath))
            QFile::remove(savePath);
        if (QFile::rename(tempFilePath, savePath)) {
            setStatusMessage(QStringLiteral("Saved \"%1\" to your machine.").arg(name));
        } else if (QFile::copy(tempFilePath, savePath)) {
            QFile::remove(tempFilePath);
            setStatusMessage(QStringLiteral("Saved \"%1\" to your machine.").arg(name));
        } else {
            QFile::remove(tempFilePath);
            setStatusMessage(QStringLiteral("Could not save \"%1\".").arg(name));
        }
    });
    connect(dialog, &QFileDialog::rejected, this, [tempFilePath]() {
        QFile::remove(tempFilePath);
    });

    dialog->open();
}

void FileManagerController::onFileDataReceived(const QString &path, const QString &name, qint64, const QByteArray &bytes)
{
    if (path.startsWith(QLatin1String("push://"))) {
        const QString savePath = uniqueDownloadPath(name);
        const QString savedName = QFileInfo(savePath).fileName();
        QFile out(savePath);
        if (out.open(QIODevice::WriteOnly)) {
            out.write(bytes);
            out.close();
            m_incomingBatchSavedCount += 1;
            const QString msg = m_incomingBatchTotal > 1
                ? QStringLiteral("Received %1/%2 \u2192 Downloads: \"%3\"").arg(m_incomingBatchIndex).arg(m_incomingBatchTotal).arg(savedName)
                : QStringLiteral("Received \"%1\" \u2192 Downloads.").arg(savedName);
            setStatusMessage(msg);
            if (m_incomingBatchIndex >= m_incomingBatchTotal) {
                setTransferState(false, false, QString(), 0.0, 1, 1);
                const QString summary = m_incomingBatchSavedCount > 1
                    ? QStringLiteral("Received %1 files \u2192 Downloads").arg(m_incomingBatchSavedCount)
                    : QStringLiteral("Received \"%1\" \u2192 Downloads").arg(savedName);
                showTransferToast(summary, true);
                emit filePushedFromPhone(summary, savePath);
                m_incomingBatchSavedCount = 0;
                m_incomingBatchIndex = 1;
                m_incomingBatchTotal = 1;
            }
        } else {
            setTransferState(false, false, QString(), 0.0, 1, 1);
            setStatusMessage(QStringLiteral("Could not save \"%1\": %2").arg(name, out.errorString()));
        }
        return;
    }

    if (path == m_pendingPreviewPath) {
        m_pendingPreviewPath.clear();
        setStatusMessage(QString());
        showPreviewFor(name, bytes);
        return;
    }

    if (path != m_pendingDownloadPath)
        return;
    m_pendingDownloadPath.clear();

    // A non-blocking QFileDialog (via open() + fileSelected) rather than
    // the static getSaveFileName(), which nests its own event loop and
    // would otherwise freeze the rest of the UI (screen mirroring, call/
    // notification updates) for as long as the save dialog is open.
    // DontUseNativeDialog keeps behavior consistent across platforms and
    // is what makes this path automatable in a test (see
    // objectName-based lookup + selectFile()/accept() in the test suite);
    // native dialogs on some Linux desktops don't reliably respond to
    // being driven programmatically the way this in-process one does.
    auto *dialog = new QFileDialog(nullptr, QStringLiteral("Save file from the obelisk"));
    dialog->setObjectName(QStringLiteral("downloadSaveDialog"));
    dialog->setAcceptMode(QFileDialog::AcceptSave);
    dialog->setFileMode(QFileDialog::AnyFile);
    dialog->setOption(QFileDialog::DontUseNativeDialog, true);
    dialog->selectFile(name);
    dialog->setAttribute(Qt::WA_DeleteOnClose);

    connect(dialog, &QFileDialog::fileSelected, this, [this, name, bytes](const QString &savePath) {
        if (savePath.isEmpty())
            return;
        QFile out(savePath);
        if (out.open(QIODevice::WriteOnly)) {
            out.write(bytes);
            out.close();
            setStatusMessage(QStringLiteral("Saved \"%1\" to your machine.").arg(name));
        } else {
            setStatusMessage(QStringLiteral("Could not save \"%1\": %2").arg(name, out.errorString()));
        }
    });

    dialog->open();
}

void FileManagerController::showPreviewFor(const QString &name, const QByteArray &bytes)
{
    const QString ext = extensionOf(name);

    if (kImageExtensions.contains(ext)) {
        auto *temp = new QTemporaryFile(this);
        temp->setFileTemplate(QDir::temp().filePath(QStringLiteral("obelisk_preview_XXXXXX.") + ext));
        if (temp->open()) {
            temp->write(bytes);
            temp->close();
            m_previewTempFiles.append(temp);
            emit imagePreviewReady(name, QUrl::fromLocalFile(temp->fileName()).toString());
            return;
        }
        delete temp;
    }

    if (kTextExtensions.contains(ext)) {
        auto toUtf16 = QStringDecoder(QStringDecoder::Utf8);
        const QString text = toUtf16(bytes);
        if (toUtf16.hasError()) {
            openWithSystemDefault(name, bytes);
        } else {
            emit textPreviewReady(name, text);
        }
        return;
    }

    openWithSystemDefault(name, bytes);
}

void FileManagerController::showPreviewForFile(const QString &name, const QString &filePath)
{
    const QString ext = extensionOf(name);
    if (kImageExtensions.contains(ext)) {
        emit imagePreviewReady(name, QUrl::fromLocalFile(filePath).toString());
        return;
    }
    if (kTextExtensions.contains(ext)) {
        QFile f(filePath);
        if (f.open(QIODevice::ReadOnly)) {
            const QByteArray bytes = f.readAll();
            f.close();
            auto toUtf16 = QStringDecoder(QStringDecoder::Utf8);
            const QString text = toUtf16(bytes);
            if (!toUtf16.hasError()) {
                QFile::remove(filePath);
                emit textPreviewReady(name, text);
                return;
            }
        }
    }
    openFileWithSystemDefault(name, filePath);
}

void FileManagerController::openFileWithSystemDefault(const QString &name, const QString &filePath)
{
    if (QDesktopServices::openUrl(QUrl::fromLocalFile(filePath)))
        setStatusMessage(QStringLiteral("Opened \"%1\" with your system's default app.").arg(name));
    else
        setStatusMessage(QStringLiteral("Could not open \"%1\".").arg(name));
}

void FileManagerController::openWithSystemDefault(const QString &name, const QByteArray &bytes)
{
    // QDesktopServices::openUrl already abstracts the xdg-open/open/start
    // dance the Dart version did by hand per-platform.
    const QString filePath = QDir::temp().filePath(name);
    QFile file(filePath);
    if (file.open(QIODevice::WriteOnly)) {
        file.write(bytes);
        file.close();
        if (QDesktopServices::openUrl(QUrl::fromLocalFile(filePath)))
            setStatusMessage(QStringLiteral("Opened \"%1\" with your system's default app.").arg(name));
        else
            setStatusMessage(QStringLiteral("Could not open \"%1\".").arg(name));
    } else {
        setStatusMessage(QStringLiteral("Could not open \"%1\": %2").arg(name, file.errorString()));
    }
}

void FileManagerController::onThumbnailReceived(const QString &path, const QByteArray &imageBytes)
{
    // A plain base64 data: URL — QML's Image element loads these natively,
    // no image provider or temp file needed for the (small) thumbnails.
    const QString dataUrl = QStringLiteral("data:image/png;base64,") + QString::fromLatin1(imageBytes.toBase64());
    const int slash = path.lastIndexOf('/');
    const QString name = slash >= 0 ? path.mid(slash + 1) : path;
    m_model->setThumbnail(name, dataUrl);
}

void FileManagerController::onIncomingPushProgress(const QString &name, qint64 received, qint64 total, int batchIndex, int batchTotal, double bytesPerSec)
{
    m_incomingBatchIndex = batchIndex;
    m_incomingBatchTotal = batchTotal;
    if (batchIndex == 1 && received == 0)
        m_incomingBatchSavedCount = 0;
    const double progress = total > 0 ? static_cast<double>(received) / static_cast<double>(total) : -1.0;
    setTransferState(true, false, name, progress, batchIndex, batchTotal, bytesPerSec);
}

void FileManagerController::onTcpPushFinished(const QString &name, const QString &savedPath, int batchIndex, int batchTotal)
{
    m_incomingBatchIndex = batchIndex;
    m_incomingBatchTotal = batchTotal;
    m_incomingBatchSavedCount += 1;
    const QString msg = batchTotal > 1
        ? QStringLiteral("Received %1/%2 \u2192 Downloads: \"%3\"").arg(batchIndex).arg(batchTotal).arg(name)
        : QStringLiteral("Received \"%1\" \u2192 Downloads.").arg(name);
    setStatusMessage(msg);
    if (batchIndex >= batchTotal) {
        setTransferState(false, false, QString(), 0.0, 1, 1);
        const QString summary = m_incomingBatchSavedCount > 1
            ? QStringLiteral("Received %1 files \u2192 Downloads").arg(m_incomingBatchSavedCount)
            : QStringLiteral("Received \"%1\" \u2192 Downloads").arg(name);
        showTransferToast(summary, true);
        emit filePushedFromPhone(summary, savedPath);
        m_incomingBatchSavedCount = 0;
        m_incomingBatchIndex = 1;
        m_incomingBatchTotal = 1;
    }
}

void FileManagerController::onUploadProgress(const QString &name, qint64 sent, qint64 total, double bytesPerSec)
{
    m_uploading = true;
    m_uploadProgress = total > 0 ? static_cast<double>(sent) / static_cast<double>(total) : 1.0;
    emit uploadStateChanged();
    setTransferState(true, true, name, m_uploadProgress, qMax(1, m_uploadBatchIndex), qMax(1, m_uploadBatchTotal), bytesPerSec);
    const int pct = static_cast<int>(m_uploadProgress * 100.0);
    const QString speed = formatSpeed(bytesPerSec);
    if (speed.isEmpty()) {
        setStatusMessage(QStringLiteral("Beaming \"%1\"\u2026 %2%").arg(name).arg(pct));
    } else {
        setStatusMessage(QStringLiteral("Beaming \"%1\"\u2026 %2% \u00B7 %3").arg(name).arg(pct).arg(speed));
    }
}

void FileManagerController::onUploadFinished(const QString &name, const QString &dir)
{
    setStatusMessage(QStringLiteral("Sent \"%1\" to phone.").arg(name));
    if (!m_uploadQueue.isEmpty()) {
        startNextUpload();
    } else {
        const int totalSent = qMax(1, m_uploadBatchTotal);
        m_uploadBatchIndex = 0;
        m_uploadBatchTotal = 0;
        m_uploading = false;
        m_uploadProgress = 0.0;
        emit uploadStateChanged();
        setTransferState(false, true, QString(), 0.0, 1, 1);
        showTransferToast(
            totalSent > 1
                ? QStringLiteral("Sent %1 files to phone").arg(totalSent)
                : QStringLiteral("Sent \"%1\" to phone").arg(name),
            false
        );
        if (dir == m_currentPath || m_currentPath.isEmpty()) {
            refresh();
        }
    }
}

void FileManagerController::onErrorOccurred(const QString &message)
{
    if (m_uploading) {
        m_uploading = false;
        m_uploadProgress = 0.0;
        m_uploadQueue.clear();
        m_uploadBatchIndex = 0;
        m_uploadBatchTotal = 0;
        emit uploadStateChanged();
    }
    if (m_transferActive) {
        setTransferState(false, false, QString(), 0.0, 1, 1);
    }
    setStatusMessage(message);
    setLoading(false);
}

void FileManagerController::setStatusMessage(const QString &message)
{
    if (m_statusMessage == message)
        return;
    m_statusMessage = message;
    emit statusMessageChanged();
}

void FileManagerController::setLoading(bool loading)
{
    if (m_loading == loading)
        return;
    m_loading = loading;
    emit loadingChanged();
}
