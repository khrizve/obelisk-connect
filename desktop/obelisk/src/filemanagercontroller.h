#pragma once

#include <QObject>
#include <QSet>
#include <QHash>
#include <QTemporaryFile>
#include <QTimer>
#include <QUrl>

#include "fileentrymodel.h"

class TowerServer;

/// Port of the business logic inside file_manager_tab.dart's State class —
/// path navigation, tracking whether a getFile() reply is for a preview or
/// a download, extension-based preview routing, and thumbnail caching.
/// Kept separate from TowerServer (which stays a thin protocol layer) and
/// from FileManagerTab.qml (which stays presentation-only), the same
/// split used for the desktop notifier.
class FileManagerController : public QObject
{
    Q_OBJECT

    Q_PROPERTY(QString currentPath READ currentPath NOTIFY currentPathChanged)
    Q_PROPERTY(bool loading READ loading NOTIFY loadingChanged)
    Q_PROPERTY(QString statusMessage READ statusMessage NOTIFY statusMessageChanged)
    Q_PROPERTY(bool uploading READ uploading NOTIFY uploadStateChanged)
    Q_PROPERTY(double uploadProgress READ uploadProgress NOTIFY uploadStateChanged)
    Q_PROPERTY(bool transferActive READ transferActive NOTIFY transferStateChanged)
    Q_PROPERTY(bool transferOutgoing READ transferOutgoing NOTIFY transferStateChanged)
    Q_PROPERTY(QString transferFileName READ transferFileName NOTIFY transferStateChanged)
    Q_PROPERTY(double transferProgress READ transferProgress NOTIFY transferStateChanged)
    Q_PROPERTY(QString transferSpeedText READ transferSpeedText NOTIFY transferStateChanged)
    Q_PROPERTY(int transferIndex READ transferIndex NOTIFY transferStateChanged)
    Q_PROPERTY(int transferTotal READ transferTotal NOTIFY transferStateChanged)
    Q_PROPERTY(QString transferToastText READ transferToastText NOTIFY transferToastChanged)
    Q_PROPERTY(bool transferToastCanOpenDownloads READ transferToastCanOpenDownloads NOTIFY transferToastChanged)
    Q_PROPERTY(FileEntryModel *model READ model CONSTANT)

public:
    explicit FileManagerController(TowerServer *server, QObject *parent = nullptr);

    QString currentPath() const { return m_currentPath; }
    bool loading() const { return m_loading; }
    QString statusMessage() const { return m_statusMessage; }
    bool uploading() const { return m_uploading; }
    double uploadProgress() const { return m_uploadProgress; }
    bool transferActive() const { return m_transferActive; }
    bool transferOutgoing() const { return m_transferOutgoing; }
    QString transferFileName() const { return m_transferFileName; }
    double transferProgress() const { return m_transferProgress; }
    QString transferSpeedText() const { return m_transferSpeedText; }
    int transferIndex() const { return m_transferIndex; }
    int transferTotal() const { return m_transferTotal; }
    QString transferToastText() const { return m_transferToastText; }
    bool transferToastCanOpenDownloads() const { return m_transferToastCanOpenDownloads; }
    FileEntryModel *model() const { return m_model; }

public slots:
    /// Kicks off the initial listing — call once after construction.
    void start();

    void navigate(const QString &path);
    void goUp();
    void refresh();

    /// row is an index into `model`; dispatches to navigate() for
    /// directories or preview() for files, same as _GridTile's onOpen.
    void openRow(int row);
    void downloadRow(int row);

    /// Called from the grid delegate (mirrors _maybeRequestThumbnail) —
    /// safe to call repeatedly, guarded by m_requestedThumbnails.
    void requestThumbnailIfNeeded(int row);

    void pickAndUploadFile();
    void uploadUrls(const QList<QUrl> &urls);
    Q_INVOKABLE void openDownloadsFolder();
    Q_INVOKABLE void dismissTransferToast();

signals:
    void currentPathChanged();
    void loadingChanged();
    void statusMessageChanged();
    void uploadStateChanged();
    void transferStateChanged();
    void transferToastChanged();
    void filePushedFromPhone(const QString &name, const QString &savedPath);

    /// Opens an image preview dialog in QML with this file:// URL.
    void imagePreviewReady(const QString &name, const QString &fileUrl);
    /// Opens a text preview dialog in QML with this decoded content.
    void textPreviewReady(const QString &name, const QString &text);

private slots:
    void onDirListingReceived(const QString &path, const QVariantList &entries);
    void onFileProgress(const QString &path, qint64 received, qint64 total, double bytesPerSec);
    void onFileDataReceived(const QString &path, const QString &name, qint64 size, const QByteArray &bytes);
    void onFileTransferComplete(const QString &path, const QString &name, qint64 size, const QString &tempFilePath);
    void onThumbnailReceived(const QString &path, const QByteArray &imageBytes);
    void onIncomingPushProgress(const QString &name, qint64 received, qint64 total, int batchIndex, int batchTotal, double bytesPerSec);
    void onTcpPushFinished(const QString &name, const QString &savedPath, int batchIndex, int batchTotal);
    void onUploadProgress(const QString &name, qint64 sent, qint64 total, double bytesPerSec);
    void onUploadFinished(const QString &name, const QString &dir);
    void onErrorOccurred(const QString &message);

private:
    QString fullPathFor(const QString &name) const;
    void uploadLocalPaths(const QStringList &paths);
    void startNextUpload();
    void setTransferState(bool active, bool outgoing, const QString &fileName, double progress, int index, int total, double bytesPerSec = 0.0);
    void showTransferToast(const QString &text, bool canOpenDownloads);
    QString uniqueDownloadPath(const QString &name) const;
    void preview(const QString &fullPath, const QString &name);
    void setStatusMessage(const QString &message);
    void setLoading(bool loading);
    static QString extensionOf(const QString &name);
    static QString formatSize(qint64 bytes);
    static QString formatSpeed(double bytesPerSec);
    void showPreviewFor(const QString &name, const QByteArray &bytes);
    void showPreviewForFile(const QString &name, const QString &filePath);
    void openWithSystemDefault(const QString &name, const QByteArray &bytes);
    void openFileWithSystemDefault(const QString &name, const QString &filePath);

    TowerServer *m_server = nullptr;
    FileEntryModel *m_model = nullptr;

    QString m_currentPath;
    bool m_loading = true;
    QString m_statusMessage;
    bool m_uploading = false;
    double m_uploadProgress = 0.0;
    QStringList m_uploadQueue;
    int m_uploadBatchIndex = 0;
    int m_uploadBatchTotal = 0;

    bool m_transferActive = false;
    bool m_transferOutgoing = false;
    QString m_transferFileName;
    double m_transferProgress = 0.0;
    QString m_transferSpeedText;
    int m_transferIndex = 1;
    int m_transferTotal = 1;
    int m_incomingBatchIndex = 1;
    int m_incomingBatchTotal = 1;
    int m_incomingBatchSavedCount = 0;

    QString m_transferToastText;
    bool m_transferToastCanOpenDownloads = false;
    QTimer *m_toastTimer = nullptr;

    QString m_pendingPreviewPath;
    QString m_pendingDownloadPath;
    QSet<QString> m_requestedThumbnails;

    // Kept alive for the process lifetime, same as the Dart version writing
    // into the OS temp dir without cleanup — an external viewer/OS default
    // app may still be reading the file after this call returns.
    QList<QTemporaryFile *> m_previewTempFiles;
};
