#pragma once

#include <QObject>
#include <QQmlEngine>
#include <QWebSocketServer>
#include <QWebSocket>
#include <QTcpServer>
#include <QTcpSocket>
#include <QUdpSocket>
#include <QTimer>
#include <QElapsedTimer>
#include <QJsonObject>
#include <QImage>
#include <QFile>
#include <QHash>
#include <QList>
#include <QMutex>
#include <QThread>
#include <atomic>
#include <memory>

/// The PC side is always the WebSocket SERVER. The phone dials in after
/// scanning a rotating QR "sigil" containing {ip, port, token}. Only one
/// phone is meant to be bound at a time, matching the personal-use design.
///
/// This is a straight port of lib/services/tower_server.dart's connection,
/// auth, and screen-mirroring logic. The other message types the Dart
/// version handles (call, notification, dir_listing, file_*, thumbnail_data)
/// are intentionally left as a single TODO switch case below — wire them
/// up chamber by chamber the same way `frame` is done here.
class TowerServer : public QObject
{
    Q_OBJECT
    QML_ELEMENT
    QML_UNCREATABLE("Created once in main.cpp and exposed as the towerServer context property.")
    // Exposed to QML as a context property ("towerServer") set up in
    // main.cpp, rather than QML_SINGLETON — that way main.cpp keeps a
    // live handle to call start() once the engine is ready. QML_ELEMENT
    // is kept only so the Status enum is visible as TowerServer.Connected
    // etc. from QML; QML_UNCREATABLE blocks `TowerServer {}` in QML itself.

    Q_PROPERTY(QString qrPayload READ qrPayload NOTIFY qrPayloadChanged)
    Q_PROPERTY(QString localIp READ localIp NOTIFY qrPayloadChanged)
    Q_PROPERTY(Status status READ status NOTIFY statusChanged)
    Q_PROPERTY(QString deviceName READ deviceName NOTIFY deviceNameChanged)
    Q_PROPERTY(bool isBound READ isBound NOTIFY statusChanged)
    Q_PROPERTY(QString trustedDevice READ trustedDevice NOTIFY trustedDeviceChanged)
    Q_PROPERTY(bool hasTrustedDevice READ hasTrustedDevice NOTIFY trustedDeviceChanged)
    Q_PROPERTY(QString screenQuality READ screenQuality WRITE setScreenQuality NOTIFY screenQualityChanged)
    Q_PROPERTY(bool h264Supported READ h264Supported CONSTANT)
    Q_PROPERTY(bool remoteControlAvailable READ remoteControlAvailable NOTIFY remoteControlAvailableChanged)

public:
    enum Status { Waiting, Connected, Disconnected };
    Q_ENUM(Status)

    explicit TowerServer(QObject *parent = nullptr);
    ~TowerServer() override;

    QString qrPayload() const { return m_qrPayload; }
    QString localIp() const { return m_localIp; }
    Status status() const { return m_status; }
    QString deviceName() const { return m_deviceName; }
    bool isBound() const { return m_activeSocket != nullptr; }
    QString trustedDevice() const { return m_trustedDevice; }
    bool hasTrustedDevice() const { return !m_trustedKey.isEmpty(); }
    QString screenQuality() const { return m_screenQuality; }
    bool h264Supported() const {
#ifdef OBELISK_HAS_FFMPEG
        return true;
#else
        return false;
#endif
    }
    bool remoteControlAvailable() const { return m_remoteControlAvailable; }

    static constexpr quint16 kPort = 53211;
    static constexpr quint16 kTcpPort = 53212;
    static constexpr quint16 kDiscoveryPort = 53213;
    static constexpr int kTokenLifetimeMs = 20000; // matches tokenLifetime in tower_server.dart

    static QString uniqueDownloadPath(const QString &name);

public slots:
    /// Opens the WebSocket server and starts the rotating-sigil timer.
    /// Call once, e.g. from main.cpp after the QML engine is up.
    void start();

    /// Screen chamber controls — sends {"type":"start_screen"} / stop_screen / change_screen.
    void startScreen();
    void stopScreen();
    void changeScreen();
    void setScreenQuality(const QString &mode);

    /// Remote control input injection (requires Android Accessibility Service enabled).
    void sendInputTap(double x, double y, int durationMs = 45);
    void sendInputSwipe(double x1, double y1, double x2, double y2, int durationMs = 200);
    void sendInputScroll(double x, double y, double dx, double dy);
    void sendInputNav(const QString &key);
    void sendInputText(const QString &text);
    void sendInputKey(const QString &key);

    /// File Manager chamber controls — see tower_server.dart's listDir/
    /// getFile/getThumbnail. Responses come back asynchronously via the
    /// dirListingReceived/fileProgress/fileDataReceived/thumbnailReceived
    /// signals below, matched up by `path`.
    void listDir(const QString &path);
    void getFile(const QString &path);
    void getThumbnail(const QString &path);

    /// Forcibly drops the current phone binding and resumes rotating a
    /// fresh sigil, same as the Dart sever().
    void sever();

    /// Revokes the saved trusted pairing key and drops any active link.
    void forgetTrustedDevice();

    /// Phase 1 two-way helpers: send clipboard text and stream local files to phone.
    void sendClipboard(const QString &text);
    void uploadFile(const QString &localFilePath, const QString &remoteDir, int batchIndex = 1, int batchTotal = 1);

signals:
    void qrPayloadChanged();
    void statusChanged();
    void deviceNameChanged();
    void trustedDeviceChanged();
    void screenQualityChanged();
    void remoteControlAvailableChanged();
    void screenApprovalPending();
    void clipboardReceived(const QString &text);
    void incomingPushProgress(const QString &name, qint64 received, qint64 total, int batchIndex, int batchTotal, double bytesPerSec);
    void tcpPushFinished(const QString &name, const QString &savedPath, int batchIndex, int batchTotal);
    void uploadProgress(const QString &name, qint64 sent, qint64 total, double bytesPerSec);
    void uploadFinished(const QString &name, const QString &dir);

    /// One JPEG frame of the mirrored screen. width/height are the
    /// reported source-display dimensions (for aspect-ratio bookkeeping;
    /// the JPEG itself is already sized to match).
    void frameReceived(const QByteArray &jpegBytes, int width, int height);

    /// Decoded video frame from the hardware H.264 TCP mirroring stream.
    void frameImageReceived(const QImage &image);

    /// Lightweight notification for QML after frameProvider updates (avoids
    /// marshalling QImage into JavaScript on every frame).
    void frameDecoded(int width, int height);

    /// A call state transition: state is "ringing" | "offhook" | "idle".
    /// atEpochMs is stamped on receipt here (QDateTime::currentMSecsSinceEpoch()),
    /// matching CallEvent.fromJson's `at: DateTime.now()` in the Dart model —
    /// the phone doesn't send a timestamp, so this is local receive time.
    void callReceived(const QString &state, const QString &number, const QString &name, qint64 atEpochMs);

    /// postTimeMs is the phone's own posted-at timestamp (unlike callReceived's
    /// atEpochMs), matching NotificationItem.postTime straight from the JSON.
    void notificationReceived(const QString &key, const QString &app, const QString &title,
                               const QString &text, qint64 postTimeMs);
    void notificationRemoved(const QString &key);

    /// entries: list of QVariantMap{name, isDir, size, modified}, straight
    /// from FileEntry.fromJson's fields — kept as QVariantList here since
    /// FileManagerController is what turns this into FileEntryModel rows.
    void dirListingReceived(const QString &path, const QVariantList &entries);

    /// Fires once per file_meta (received=0) and once per file_chunk or throttled TCP chunk.
    void fileProgress(const QString &path, qint64 received, qint64 total, double bytesPerSec);

    /// Fires once the matching file_complete arrives (legacy WS fallback),
    /// with the fully reassembled bytes.
    void fileDataReceived(const QString &path, const QString &name, qint64 size, const QByteArray &bytes);

    /// Fires once a direct TCP get_file stream completes and is flushed to tempFilePath.
    void fileTransferComplete(const QString &path, const QString &name, qint64 size, const QString &tempFilePath);

    void thumbnailReceived(const QString &path, const QByteArray &imageBytes);

    void errorOccurred(const QString &message);

private slots:
    void onNewConnection();
    void onTextMessageReceived(const QString &message);
    void onBinaryMessageReceived(const QByteArray &message);
    void onSocketDisconnected();
    void onRawTcpConnection(qintptr socketDescriptor);
    void onDiscoveryDatagram();

private:
    enum class TcpKind { UploadToPhone, PushFromPhone, FetchFromPhone, ScreenStream };

    struct PendingTcpTransfer {
        TcpKind kind = TcpKind::UploadToPhone;
        QString id;
        QString remotePath;
        QString dir;
        QString name;
        QString localPath;
        QString finalPath;
        qint64 totalSize = 0;
        int batchIndex = 1;
        int batchTotal = 1;
        std::shared_ptr<std::atomic<bool>> streamCancel;
    };

    struct WorkerHandle {
        QThread *thread = nullptr;
        std::shared_ptr<std::atomic<bool>> cancelFlag;
    };

    void startTokenRotation();
    void rotateToken();
    void refreshLocalIp();
    void handleMessage(QWebSocket *socket, const QJsonObject &json);
    void send(const QJsonObject &message);
    void setStatus(Status status);
    void runTcpWorker(qintptr socketDescriptor, std::shared_ptr<std::atomic<bool>> cancelFlag);
    void cancelAllTransfers();
    void cancelScreenStream();
    void sendScreenCommand(const QString &type);
    bool hasActiveUpload() const;
    static QString resolveLocalIp();

    QWebSocketServer *m_server = nullptr;
    QTcpServer *m_tcpServer = nullptr;
    QUdpSocket *m_discoverySocket = nullptr;
    quint16 m_tcpPort = 0;
    QWebSocket *m_activeSocket = nullptr;
    QTimer *m_tokenTimer = nullptr;
    QTimer *m_ipWatchTimer = nullptr;

    QString m_currentToken;
    QString m_localIp;
    QString m_qrPayload;
    QString m_deviceName;
    QString m_trustedKey;
    QString m_trustedDevice;
    QString m_screenQuality = QStringLiteral("auto");
    bool m_remoteControlAvailable = false;
    Status m_status = Waiting;

    /// Legacy WS chunked file transfer fallback, keyed by remote path.
    struct InFlightTransfer {
        QString name;
        qint64 totalSize = 0;
        QByteArray buffer;
        qint64 received = 0;
        int batchIndex = 1;
        int batchTotal = 1;
    };
    QHash<QString, InFlightTransfer> m_transfers;

    mutable QMutex m_pendingMutex;
    QHash<QString, PendingTcpTransfer> m_pendingTcp;
    QList<WorkerHandle> m_tcpWorkers;
    std::atomic<int> m_activeUploadCount{0};
    std::shared_ptr<std::atomic<bool>> m_screenCancelFlag;
};
