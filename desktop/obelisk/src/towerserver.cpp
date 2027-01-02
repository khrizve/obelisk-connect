#include "towerserver.h"
#include "h264decoder.h"

#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonArray>
#include <QNetworkInterface>
#include <QUuid>
#include <QDateTime>
#include <QDebug>
#include <QSettings>
#include <QSysInfo>
#include <QFileInfo>
#include <QDir>
#include <QStandardPaths>
#include <QAbstractSocket>
#include <QMutexLocker>
#include <QMetaObject>
#include <QCryptographicHash>
#include <QtEndian>
#include <functional>
#include <limits>

namespace {
constexpr qint64 kTcpChunkSize = 1024 * 1024;
constexpr qint64 kMaxTcpBufferedBytes = 4 * 1024 * 1024;
constexpr int kMaxHandshakeBytes = 128;
constexpr qint64 kProgressEmitIntervalMs = 100;
constexpr qint64 kHandshakeTimeoutMs = 5000;

class RawTcpServer : public QTcpServer
{
public:
    explicit RawTcpServer(std::function<void(qintptr)> onAccept, QObject *parent = nullptr)
        : QTcpServer(parent)
        , m_onAccept(std::move(onAccept))
    {}

protected:
    void incomingConnection(qintptr handle) override
    {
        if (m_onAccept)
            m_onAccept(handle);
    }

private:
    std::function<void(qintptr)> m_onAccept;
};
}

TowerServer::TowerServer(QObject *parent)
    : QObject(parent)
    , m_server(new QWebSocketServer(QStringLiteral("Obelisk"),
                                     QWebSocketServer::NonSecureMode, this))
    , m_tcpServer(new RawTcpServer([this](qintptr sd) { onRawTcpConnection(sd); }, this))
    , m_discoverySocket(new QUdpSocket(this))
    , m_tokenTimer(new QTimer(this))
    , m_ipWatchTimer(new QTimer(this))
{
    QSettings settings;
    m_trustedKey = settings.value(QStringLiteral("trusted/key")).toString();
    m_trustedDevice = settings.value(QStringLiteral("trusted/device")).toString();
    const QString savedQuality = settings.value(QStringLiteral("screen/quality"), QStringLiteral("auto")).toString();
    m_screenQuality = (savedQuality == QLatin1String("hd") || savedQuality == QLatin1String("low"))
        ? savedQuality
        : QStringLiteral("auto");

    connect(m_server, &QWebSocketServer::newConnection, this, &TowerServer::onNewConnection);
    connect(m_discoverySocket, &QUdpSocket::readyRead, this, &TowerServer::onDiscoveryDatagram);

    m_tokenTimer->setInterval(kTokenLifetimeMs);
    connect(m_tokenTimer, &QTimer::timeout, this, [this] {
        if (!isBound())
            rotateToken();
    });

    m_ipWatchTimer->setInterval(3000);
    connect(m_ipWatchTimer, &QTimer::timeout, this, &TowerServer::refreshLocalIp);
}

TowerServer::~TowerServer()
{
    cancelAllTransfers();
    const auto workers = m_tcpWorkers;
    m_tcpWorkers.clear();
    for (const auto &w : workers) {
        if (w.thread) {
            w.thread->disconnect(this);
            w.thread->wait(2000);
            delete w.thread;
        }
    }
    if (m_discoverySocket->isOpen())
        m_discoverySocket->close();
    if (m_tcpServer->isListening())
        m_tcpServer->close();
    if (m_server->isListening())
        m_server->close();
}

void TowerServer::start()
{
    m_localIp = resolveLocalIp();

    if (!m_server->listen(QHostAddress::AnyIPv4, kPort)) {
        emit errorOccurred(QStringLiteral("Could not open the obelisk's gate on port %1: %2")
                                .arg(kPort)
                                .arg(m_server->errorString()));
        return;
    }

    if (m_tcpServer->listen(QHostAddress::AnyIPv4, kTcpPort) ||
        m_tcpServer->listen(QHostAddress::AnyIPv4, 0)) {
        m_tcpPort = m_tcpServer->serverPort();
        qInfo() << "Obelisk direct TCP stream listening on port" << m_tcpPort;
    } else {
        m_tcpPort = 0;
        qWarning() << "Could not start direct TCP stream server:" << m_tcpServer->errorString();
    }

    if (m_discoverySocket->bind(QHostAddress::AnyIPv4, kDiscoveryPort,
                                QUdpSocket::ShareAddress | QUdpSocket::ReuseAddressHint)) {
        qInfo() << "Obelisk UDP discovery listening on port" << kDiscoveryPort;
    } else {
        qWarning() << "Could not bind UDP discovery port" << kDiscoveryPort << ":"
                   << m_discoverySocket->errorString();
    }

    m_ipWatchTimer->start();
    setStatus(Waiting);
    startTokenRotation();
}

QString TowerServer::uniqueDownloadPath(const QString &name)
{
    QString baseDir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation);
    if (baseDir.isEmpty())
        baseDir = QDir::homePath();
    QDir().mkpath(baseDir);

    const QString safeName = QFileInfo(name).fileName().isEmpty()
        ? QStringLiteral("shared_file")
        : QFileInfo(name).fileName();
    const QFileInfo info(safeName);
    const QString base = info.completeBaseName().isEmpty() ? safeName : info.completeBaseName();
    const QString ext = info.suffix();

    QString candidate = QDir(baseDir).filePath(safeName);
    int counter = 1;
    while (QFileInfo::exists(candidate) || QFileInfo::exists(candidate + QLatin1String(".obeliskpart"))) {
        const QString numbered = ext.isEmpty()
            ? QStringLiteral("%1 (%2)").arg(base).arg(counter)
            : QStringLiteral("%1 (%2).%3").arg(base).arg(counter).arg(ext);
        candidate = QDir(baseDir).filePath(numbered);
        ++counter;
    }
    return candidate;
}

QString TowerServer::resolveLocalIp()
{
    static const QStringList kVirtualPrefixes = {
        QStringLiteral("tailscale"),
        QStringLiteral("docker"),
        QStringLiteral("br-"),
        QStringLiteral("virbr"),
        QStringLiteral("veth"),
        QStringLiteral("wg"),
        QStringLiteral("tun"),
        QStringLiteral("tap"),
        QStringLiteral("utun"),
        QStringLiteral("zt"),
        QStringLiteral("vmnet"),
        QStringLiteral("vboxnet"),
        QStringLiteral("cni"),
        QStringLiteral("flannel"),
        QStringLiteral("kube"),
        QStringLiteral("podman"),
    };

    QString bestIp;
    int bestScore = std::numeric_limits<int>::min();

    const auto interfaces = QNetworkInterface::allInterfaces();
    for (const QNetworkInterface &iface : interfaces) {
        const auto flags = iface.flags();
        if (!flags.testFlag(QNetworkInterface::IsUp) ||
            !flags.testFlag(QNetworkInterface::IsRunning) ||
            flags.testFlag(QNetworkInterface::IsLoopBack)) {
            continue;
        }

        const QString name = iface.name().toLower();
        bool isVirtual = false;
        for (const QString &prefix : kVirtualPrefixes) {
            if (name.startsWith(prefix)) {
                isVirtual = true;
                break;
            }
        }
        const bool isUsbTether = name.contains(QLatin1String("usb")) ||
                                 name.contains(QLatin1String("rndis")) ||
                                 name.contains(QLatin1String("ncm"));
        const bool isPhysical = iface.type() == QNetworkInterface::Wifi ||
                                iface.type() == QNetworkInterface::Ethernet ||
                                name.startsWith(QLatin1String("wl")) ||
                                name.startsWith(QLatin1String("en")) ||
                                name.startsWith(QLatin1String("eth"));

        for (const QNetworkAddressEntry &entry : iface.addressEntries()) {
            const QHostAddress addr = entry.ip();
            if (addr.protocol() != QAbstractSocket::IPv4Protocol || addr.isLoopback())
                continue;

            bool ok = false;
            const quint32 ipv4 = addr.toIPv4Address(&ok);
            if (!ok || (ipv4 & 0xFFFF0000u) == 0xA9FE0000u) // skip link-local 169.254/16
                continue;

            int score = 0;
            if (isVirtual)
                score -= 200;
            if ((ipv4 & 0xFFC00000u) == 0x64400000u) // CGNAT 100.64.0.0/10 (e.g. Tailscale)
                score -= 150;
            if (isUsbTether || (ipv4 & 0xFFFFFF00u) == 0xC0A82A00u) // 192.168.42.*
                score += 120;
            if (isPhysical)
                score += 80;
            if ((ipv4 & 0xFFFF0000u) == 0xC0A80000u || // 192.168.0.0/16
                (ipv4 & 0xFF000000u) == 0x0A000000u || // 10.0.0.0/8
                (ipv4 & 0xFFF00000u) == 0xAC100000u) { // 172.16.0.0/12
                score += 40;
            }

            if (score > bestScore) {
                bestScore = score;
                bestIp = addr.toString();
            }
        }
    }

    return bestIp.isEmpty() ? QStringLiteral("127.0.0.1") : bestIp;
}

void TowerServer::refreshLocalIp()
{
    const QString nextIp = resolveLocalIp();
    if (nextIp == m_localIp)
        return;

    qInfo() << "Obelisk local IP changed:" << m_localIp << "->" << nextIp;
    m_localIp = nextIp;
    if (!isBound()) {
        rotateToken();
    } else {
        emit qrPayloadChanged();
    }
}

void TowerServer::onDiscoveryDatagram()
{
    while (m_discoverySocket->hasPendingDatagrams()) {
        QByteArray data;
        data.resize(static_cast<int>(m_discoverySocket->pendingDatagramSize()));
        QHostAddress senderAddr;
        quint16 senderPort = 0;
        if (m_discoverySocket->readDatagram(data.data(), data.size(), &senderAddr, &senderPort) <= 0)
            continue;

        if (isBound() || m_trustedKey.isEmpty())
            continue;

        const QJsonDocument doc = QJsonDocument::fromJson(data);
        if (!doc.isObject())
            continue;

        const QJsonObject obj = doc.object();
        if (obj.value("type").toString() != QLatin1String("discover"))
            continue;

        const QString offeredHash = obj.value("pairKeyHash").toString().toLower();
        const QString expectedHash = QString::fromLatin1(
            QCryptographicHash::hash(m_trustedKey.toUtf8(), QCryptographicHash::Sha256).toHex());
        if (offeredHash.isEmpty() || offeredHash != expectedHash)
            continue;

        const QByteArray reply = QJsonDocument(QJsonObject{
            {"type", "discover_reply"},
            {"port", static_cast<int>(kPort)},
            {"hostName", QSysInfo::machineHostName()},
        }).toJson(QJsonDocument::Compact);

        m_discoverySocket->writeDatagram(reply, senderAddr, senderPort);
    }
}

void TowerServer::startTokenRotation()
{
    rotateToken();
    m_tokenTimer->start();
}

void TowerServer::rotateToken()
{
    m_localIp = resolveLocalIp();
    m_currentToken = QUuid::createUuid().toString(QUuid::WithoutBraces);

    const QJsonObject payload{
        {"v", 1},
        {"ip", m_localIp},
        {"port", static_cast<int>(kPort)},
        {"token", m_currentToken},
        {"name", QStringLiteral("Obelisk")},
    };

    m_qrPayload = QString::fromUtf8(QJsonDocument(payload).toJson(QJsonDocument::Compact));
    emit qrPayloadChanged();
}

void TowerServer::onNewConnection()
{
    QWebSocket *socket = m_server->nextPendingConnection();
    if (!socket)
        return;

    connect(socket, &QWebSocket::textMessageReceived, this, &TowerServer::onTextMessageReceived);
    connect(socket, &QWebSocket::binaryMessageReceived, this, &TowerServer::onBinaryMessageReceived);
    connect(socket, &QWebSocket::disconnected, this, &TowerServer::onSocketDisconnected);
}

void TowerServer::onBinaryMessageReceived(const QByteArray &message)
{
    auto *socket = qobject_cast<QWebSocket *>(sender());
    if (!socket || socket != m_activeSocket)
        return;

    emit frameReceived(message, 0, 0);
}

void TowerServer::onTextMessageReceived(const QString &message)
{
    auto *socket = qobject_cast<QWebSocket *>(sender());
    if (!socket)
        return;

    const QJsonDocument doc = QJsonDocument::fromJson(message.toUtf8());
    if (!doc.isObject())
        return;

    handleMessage(socket, doc.object());
}

void TowerServer::handleMessage(QWebSocket *socket, const QJsonObject &json)
{
    const QString type = json.value("type").toString();

    if (type == QLatin1String("auth")) {
        const QString token = json.value("token").toString();
        const QString pairKey = json.value("pairKey").toString();
        const QString device = json.value("device").toString(QStringLiteral("Unknown device"));

        const bool qrAuthOk = !token.isEmpty() && token == m_currentToken;
        const bool pairAuthOk = !pairKey.isEmpty() && !m_trustedKey.isEmpty() && pairKey == m_trustedKey;

        if (m_activeSocket == nullptr && (qrAuthOk || pairAuthOk)) {
            m_activeSocket = socket;
            m_tokenTimer->stop();

            if (qrAuthOk && m_trustedKey.isEmpty()) {
                m_trustedKey = QUuid::createUuid().toString(QUuid::Id128)
                               + QUuid::createUuid().toString(QUuid::Id128);
            }
            if (m_trustedDevice != device || qrAuthOk) {
                m_trustedDevice = device;
                QSettings settings;
                settings.setValue(QStringLiteral("trusted/key"), m_trustedKey);
                settings.setValue(QStringLiteral("trusted/device"), m_trustedDevice);
                emit trustedDeviceChanged();
            }

            socket->sendTextMessage(QString::fromUtf8(
                QJsonDocument(QJsonObject{
                    {"type", "auth_ok"},
                    {"pairKey", m_trustedKey},
                    {"hostName", QSysInfo::machineHostName()},
                }).toJson(QJsonDocument::Compact)));

            setStatus(Connected);
            m_deviceName = device;
            emit deviceNameChanged();
        } else {
            const QString reason = !pairKey.isEmpty()
                ? QStringLiteral("This vessel is no longer trusted. Scan a new sigil to bind.")
                : QStringLiteral("The sigil has faded. Reopen the obelisk to conjure a new one.");
            socket->sendTextMessage(QString::fromUtf8(QJsonDocument(QJsonObject{
                {"type", "auth_fail"},
                {"reason", reason},
            }).toJson(QJsonDocument::Compact)));
        }
        return;
    }

    if (socket != m_activeSocket)
        return; // ignore unauthenticated traffic, same as the Dart guard

    if (type == QLatin1String("screen_pending")) {
        emit screenApprovalPending();
    } else if (type == QLatin1String("input_status")) {
        const bool avail = json.value("available").toBool(false);
        if (m_remoteControlAvailable != avail) {
            m_remoteControlAvailable = avail;
            emit remoteControlAvailableChanged();
        }
    } else if (type == QLatin1String("clipboard")) {
        emit clipboardReceived(json.value("text").toString());
    } else if (type == QLatin1String("tcp_push_request")) {
        if (m_tcpPort == 0) {
            emit errorOccurred(QStringLiteral("Direct TCP transfer port is unavailable."));
            return;
        }
        const QString id = json.value("transferId").toString();
        const QString rawName = json.value("name").toString(QStringLiteral("shared_file"));
        const QString safeName = QFileInfo(rawName).fileName().isEmpty()
            ? QStringLiteral("shared_file")
            : QFileInfo(rawName).fileName();
        const qint64 size = json.value("size").toVariant().toLongLong();
        const int batchIndex = qMax(1, json.value("batchIndex").toInt(1));
        const int batchTotal = qMax(1, json.value("batchTotal").toInt(1));
        if (id.isEmpty())
            return;

        const QString finalPath = uniqueDownloadPath(safeName);
        PendingTcpTransfer pending;
        pending.kind = TcpKind::PushFromPhone;
        pending.id = id;
        pending.name = QFileInfo(finalPath).fileName();
        pending.finalPath = finalPath;
        pending.localPath = finalPath + QLatin1String(".obeliskpart");
        pending.totalSize = size;
        pending.batchIndex = batchIndex;
        pending.batchTotal = batchTotal;
        {
            QMutexLocker locker(&m_pendingMutex);
            m_pendingTcp.insert(id, pending);
        }

        send({
            {"type", "tcp_push_ready"},
            {"transferId", id},
            {"port", static_cast<int>(m_tcpPort)},
        });
    } else if (type == QLatin1String("upload_ack")) {
        emit uploadFinished(json.value("name").toString(), json.value("dir").toString());
    } else if (type == QLatin1String("frame")) {
        const QByteArray bytes = QByteArray::fromBase64(json.value("data").toString().toUtf8());
        emit frameReceived(bytes, json.value("w").toInt(0), json.value("h").toInt(0));
    } else if (type == QLatin1String("call")) {
        emit callReceived(json.value("state").toString(QStringLiteral("idle")),
                           json.value("number").toString(),
                           json.value("name").toString(),
                           QDateTime::currentMSecsSinceEpoch());
    } else if (type == QLatin1String("notification")) {
        emit notificationReceived(json.value("key").toString(),
                                   json.value("app").toString(QStringLiteral("Unknown")),
                                   json.value("title").toString(),
                                   json.value("text").toString(),
                                   json.value("postTime").toVariant().toLongLong());
    } else if (type == QLatin1String("notification_removed")) {
        emit notificationRemoved(json.value("key").toString());
    } else if (type == QLatin1String("dir_listing")) {
        QVariantList entries;
        const QJsonArray arr = json.value("entries").toArray();
        for (const QJsonValue &v : arr) {
            const QJsonObject e = v.toObject();
            QVariantMap m;
            m["name"] = e.value("name").toString();
            m["isDir"] = e.value("isDir").toBool(false);
            m["size"] = e.value("size").toVariant().toLongLong();
            m["modified"] = e.value("modified").toVariant().toLongLong();
            entries.append(m);
        }
        emit dirListingReceived(json.value("path").toString(QStringLiteral("/")), entries);
    } else if (type == QLatin1String("file_meta")) {
        const QString path = json.value("path").toString();
        const qint64 size = json.value("size").toVariant().toLongLong();
        InFlightTransfer transfer;
        transfer.name = json.value("name").toString();
        transfer.totalSize = size;
        transfer.batchIndex = qMax(1, json.value("batchIndex").toInt(1));
        transfer.batchTotal = qMax(1, json.value("batchTotal").toInt(1));
        m_transfers.insert(path, transfer);
        emit fileProgress(path, 0, size, 0.0);
        if (path.startsWith(QLatin1String("push://"))) {
            emit incomingPushProgress(transfer.name, 0, size, transfer.batchIndex, transfer.batchTotal, 0.0);
        }
    } else if (type == QLatin1String("file_chunk")) {
        const QString path = json.value("path").toString();
        auto it = m_transfers.find(path);
        if (it == m_transfers.end())
            return; // meta never arrived; drop stray chunk, same as the Dart guard
        const QByteArray bytes = QByteArray::fromBase64(json.value("data").toString().toUtf8());
        it->buffer.append(bytes);
        it->received += bytes.size();
        emit fileProgress(path, it->received, it->totalSize, 0.0);
        if (path.startsWith(QLatin1String("push://"))) {
            emit incomingPushProgress(it->name, it->received, it->totalSize, it->batchIndex, it->batchTotal, 0.0);
        }
    } else if (type == QLatin1String("file_complete")) {
        const QString path = json.value("path").toString();
        auto it = m_transfers.find(path);
        if (it == m_transfers.end())
            return;
        emit fileDataReceived(path, it->name, it->totalSize, it->buffer);
        m_transfers.erase(it);
    } else if (type == QLatin1String("thumbnail_data")) {
        emit thumbnailReceived(json.value("path").toString(),
                                QByteArray::fromBase64(json.value("data").toString().toUtf8()));
    } else if (type == QLatin1String("error")) {
        emit errorOccurred(json.value("message").toString(QStringLiteral("Unknown error")));
    }
}

void TowerServer::onSocketDisconnected()
{
    auto *socket = qobject_cast<QWebSocket *>(sender());
    if (!socket)
        return;

    if (socket == m_activeSocket) {
        cancelAllTransfers();
        m_activeSocket = nullptr;
        m_transfers.clear();
        if (m_remoteControlAvailable) {
            m_remoteControlAvailable = false;
            emit remoteControlAvailableChanged();
        }
        if (!m_deviceName.isEmpty()) {
            m_deviceName.clear();
            emit deviceNameChanged();
        }
        setStatus(Disconnected);
        startTokenRotation();
    }

    socket->deleteLater();
}

void TowerServer::send(const QJsonObject &message)
{
    if (m_activeSocket) {
        m_activeSocket->sendTextMessage(
            QString::fromUtf8(QJsonDocument(message).toJson(QJsonDocument::Compact)));
    }
}

void TowerServer::cancelScreenStream()
{
    if (m_screenCancelFlag) {
        m_screenCancelFlag->store(true);
        m_screenCancelFlag.reset();
    }
    QMutexLocker locker(&m_pendingMutex);
    for (auto it = m_pendingTcp.begin(); it != m_pendingTcp.end();) {
        if (it->kind == TcpKind::ScreenStream) {
            it = m_pendingTcp.erase(it);
        } else {
            ++it;
        }
    }
}

void TowerServer::sendScreenCommand(const QString &type)
{
    cancelScreenStream();

    QJsonObject msg{
        {"type", type},
        {"mode", m_screenQuality},
    };

#ifdef OBELISK_HAS_FFMPEG
    if (m_tcpPort > 0 && m_activeSocket) {
        const QString id = QUuid::createUuid().toString(QUuid::WithoutBraces);
        auto streamCancel = std::make_shared<std::atomic<bool>>(false);
        m_screenCancelFlag = streamCancel;

        PendingTcpTransfer pending;
        pending.kind = TcpKind::ScreenStream;
        pending.id = id;
        pending.streamCancel = streamCancel;
        {
            QMutexLocker locker(&m_pendingMutex);
            m_pendingTcp.insert(id, pending);
        }

        msg.insert(QStringLiteral("codec"), QStringLiteral("h264"));
        msg.insert(QStringLiteral("transferId"), id);
        msg.insert(QStringLiteral("tcpPort"), static_cast<int>(m_tcpPort));
    }
#endif

    send(msg);
}

void TowerServer::startScreen() { sendScreenCommand(QStringLiteral("start_screen")); }
void TowerServer::stopScreen()
{
    cancelScreenStream();
    send({{"type", "stop_screen"}});
}
void TowerServer::changeScreen() { sendScreenCommand(QStringLiteral("change_screen")); }

void TowerServer::setScreenQuality(const QString &mode)
{
    const QString normalized = (mode == QLatin1String("hd") || mode == QLatin1String("low"))
        ? mode
        : QStringLiteral("auto");
    if (normalized != m_screenQuality) {
        m_screenQuality = normalized;
        QSettings settings;
        settings.setValue(QStringLiteral("screen/quality"), m_screenQuality);
        emit screenQualityChanged();
    }
    if (m_activeSocket) {
        send({{"type", "screen_quality"}, {"mode", m_screenQuality}});
    }
}

void TowerServer::listDir(const QString &path) { send({{"type", "list_dir"}, {"path", path}}); }

void TowerServer::getFile(const QString &path)
{
    if (m_tcpPort > 0 && m_activeSocket) {
        const QString id = QUuid::createUuid().toString(QUuid::WithoutBraces);
        const QString name = QFileInfo(path).fileName();
        const int dot = name.lastIndexOf('.');
        const QString ext = dot >= 0 ? name.mid(dot) : QString();
        const QString tempPath = QDir(QDir::tempPath()).filePath(
            QStringLiteral("obelisk_fetch_%1%2").arg(id, ext));

        PendingTcpTransfer pending;
        pending.kind = TcpKind::FetchFromPhone;
        pending.id = id;
        pending.remotePath = path;
        pending.name = name;
        pending.localPath = tempPath;
        {
            QMutexLocker locker(&m_pendingMutex);
            m_pendingTcp.insert(id, pending);
        }

        send({
            {"type", "get_file"},
            {"path", path},
            {"transferId", id},
            {"tcpPort", static_cast<int>(m_tcpPort)},
        });
    } else {
        send({{"type", "get_file"}, {"path", path}});
    }
}

void TowerServer::getThumbnail(const QString &path) { send({{"type", "get_thumbnail"}, {"path", path}}); }

void TowerServer::sever()
{
    cancelAllTransfers();
    if (m_activeSocket) {
        m_activeSocket->close();
        m_activeSocket = nullptr;
    }
    m_transfers.clear();
    if (!m_deviceName.isEmpty()) {
        m_deviceName.clear();
        emit deviceNameChanged();
    }
    if (m_remoteControlAvailable) {
        m_remoteControlAvailable = false;
        emit remoteControlAvailableChanged();
    }
    setStatus(Disconnected);
    startTokenRotation();
}

void TowerServer::sendInputTap(double x, double y, int durationMs)
{
    if (!m_activeSocket || !m_remoteControlAvailable)
        return;
    send({
        {"type", "input"},
        {"action", "tap"},
        {"x", qBound(0.0, x, 1.0)},
        {"y", qBound(0.0, y, 1.0)},
        {"durationMs", qBound(30, durationMs, 2000)},
    });
}

void TowerServer::sendInputSwipe(double x1, double y1, double x2, double y2, int durationMs)
{
    if (!m_activeSocket || !m_remoteControlAvailable)
        return;
    send({
        {"type", "input"},
        {"action", "swipe"},
        {"x1", qBound(0.0, x1, 1.0)},
        {"y1", qBound(0.0, y1, 1.0)},
        {"x2", qBound(0.0, x2, 1.0)},
        {"y2", qBound(0.0, y2, 1.0)},
        {"durationMs", qBound(60, durationMs, 1500)},
    });
}

void TowerServer::sendInputScroll(double x, double y, double dx, double dy)
{
    if (!m_activeSocket || !m_remoteControlAvailable)
        return;
    send({
        {"type", "input"},
        {"action", "scroll"},
        {"x", qBound(0.0, x, 1.0)},
        {"y", qBound(0.0, y, 1.0)},
        {"dx", dx},
        {"dy", dy},
    });
}

void TowerServer::sendInputNav(const QString &key)
{
    if (!m_activeSocket || !m_remoteControlAvailable || key.isEmpty())
        return;
    send({
        {"type", "input"},
        {"action", "nav"},
        {"key", key},
    });
}

void TowerServer::sendInputText(const QString &text)
{
    if (!m_activeSocket || !m_remoteControlAvailable || text.isEmpty())
        return;
    send({
        {"type", "input"},
        {"action", "text"},
        {"text", text},
    });
}

void TowerServer::sendInputKey(const QString &key)
{
    if (!m_activeSocket || !m_remoteControlAvailable || key.isEmpty())
        return;
    send({
        {"type", "input"},
        {"action", "key"},
        {"key", key},
    });
}

void TowerServer::sendClipboard(const QString &text)
{
    if (!m_activeSocket)
        return;
    send({{"type", "clipboard"}, {"text", text}});
}

bool TowerServer::hasActiveUpload() const
{
    if (m_activeUploadCount.load() > 0)
        return true;
    QMutexLocker locker(&m_pendingMutex);
    for (const auto &p : m_pendingTcp) {
        if (p.kind == TcpKind::UploadToPhone)
            return true;
    }
    return false;
}

void TowerServer::uploadFile(const QString &localFilePath, const QString &remoteDir, int batchIndex, int batchTotal)
{
    if (!m_activeSocket) {
        emit errorOccurred(QStringLiteral("No phone is connected."));
        return;
    }
    if (m_tcpPort == 0) {
        emit errorOccurred(QStringLiteral("Direct TCP transfer port is unavailable."));
        return;
    }
    if (hasActiveUpload()) {
        emit errorOccurred(QStringLiteral("Another upload is already in progress."));
        return;
    }
    QFileInfo info(localFilePath);
    if (!info.exists() || !info.isFile()) {
        emit errorOccurred(QStringLiteral("File not found: %1").arg(localFilePath));
        return;
    }

    const QString id = QUuid::createUuid().toString(QUuid::WithoutBraces);
    PendingTcpTransfer pending;
    pending.kind = TcpKind::UploadToPhone;
    pending.id = id;
    pending.dir = remoteDir;
    pending.name = info.fileName();
    pending.localPath = localFilePath;
    pending.totalSize = info.size();
    pending.batchIndex = qMax(1, batchIndex);
    pending.batchTotal = qMax(1, batchTotal);
    {
        QMutexLocker locker(&m_pendingMutex);
        m_pendingTcp.insert(id, pending);
    }

    send({
        {"type", "tcp_upload_offer"},
        {"transferId", id},
        {"port", static_cast<int>(m_tcpPort)},
        {"dir", pending.dir},
        {"name", pending.name},
        {"size", pending.totalSize},
        {"batchIndex", pending.batchIndex},
        {"batchTotal", pending.batchTotal},
    });
    emit uploadProgress(pending.name, 0, pending.totalSize, 0.0);
}

void TowerServer::onRawTcpConnection(qintptr socketDescriptor)
{
    if (!m_activeSocket) {
        QTcpSocket tmp;
        if (tmp.setSocketDescriptor(socketDescriptor))
            tmp.abort();
        return;
    }

    auto cancelFlag = std::make_shared<std::atomic<bool>>(false);
    QThread *worker = QThread::create([this, socketDescriptor, cancelFlag]() {
        runTcpWorker(socketDescriptor, cancelFlag);
    });
    m_tcpWorkers.append({worker, cancelFlag});

    connect(worker, &QThread::finished, this, [this, worker]() {
        for (int i = 0; i < m_tcpWorkers.size(); ++i) {
            if (m_tcpWorkers[i].thread == worker) {
                m_tcpWorkers.removeAt(i);
                break;
            }
        }
        worker->deleteLater();
    }, Qt::QueuedConnection);

    worker->start();
}

void TowerServer::runTcpWorker(qintptr socketDescriptor, std::shared_ptr<std::atomic<bool>> cancelFlag)
{
    QTcpSocket socket;
    if (!socket.setSocketDescriptor(socketDescriptor))
        return;

    // Intentionally leave all kernel TCP buffer sizes (SO_RCVBUF/SO_SNDBUF) and
    // TCP_NODELAY untouched so Linux auto-tuning scales up to its native 4-6 MB window.

    QByteArray handshakeBuf;
    QElapsedTimer handshakeTimer;
    handshakeTimer.start();
    int nl = -1;
    while (nl < 0) {
        if (cancelFlag->load() || handshakeTimer.elapsed() > kHandshakeTimeoutMs) {
            socket.abort();
            return;
        }
        if (socket.bytesAvailable() > 0) {
            handshakeBuf.append(socket.readAll());
            nl = handshakeBuf.indexOf('\n');
            if (nl < 0 && handshakeBuf.size() > kMaxHandshakeBytes) {
                socket.abort();
                return;
            }
            if (nl >= 0)
                break;
        }
        if (socket.state() != QAbstractSocket::ConnectedState && socket.bytesAvailable() == 0) {
            socket.abort();
            return;
        }
        socket.waitForReadyRead(250);
    }

    const QString id = QString::fromUtf8(handshakeBuf.left(nl)).trimmed();
    const QByteArray trailing = handshakeBuf.mid(nl + 1);
    handshakeBuf.clear();

    PendingTcpTransfer info;
    {
        QMutexLocker locker(&m_pendingMutex);
        auto it = m_pendingTcp.find(id);
        if (it == m_pendingTcp.end() || cancelFlag->load()) {
            socket.abort();
            return;
        }
        info = it.value();
        m_pendingTcp.erase(it);
    }

    if (info.kind == TcpKind::ScreenStream) {
        socket.setSocketOption(QAbstractSocket::LowDelayOption, 1);

        H264Decoder decoder;
        if (!decoder.init()) {
            socket.abort();
            return;
        }

        auto isCanceled = [&]() -> bool {
            return cancelFlag->load() || (info.streamCancel && info.streamCancel->load());
        };

        auto pendingGui = std::make_shared<std::atomic<int>>(0);
        QByteArray streamBuf = trailing;
        qsizetype offset = 0;

        auto ensureBytes = [&](qsizetype need) -> bool {
            while ((streamBuf.size() - offset) < need) {
                if (isCanceled())
                    return false;
                if (socket.bytesAvailable() > 0) {
                    if (offset > 256 * 1024 || offset == streamBuf.size()) {
                        streamBuf.remove(0, offset);
                        offset = 0;
                    }
                    streamBuf.append(socket.readAll());
                    continue;
                }
                if (socket.state() != QAbstractSocket::ConnectedState)
                    return false;
                socket.waitForReadyRead(100);
            }
            return true;
        };

        qInfo() << "H.264 screen stream worker started";
        while (!isCanceled()) {
            if (!ensureBytes(4))
                break;

            const quint32 len = qFromBigEndian<quint32>(
                reinterpret_cast<const uchar *>(streamBuf.constData() + offset));
            if (len == 0 || len > 8u * 1024u * 1024u) {
                qWarning() << "H.264 stream invalid frame length:" << len;
                break;
            }
            if (!ensureBytes(4 + static_cast<qsizetype>(len)))
                break;

            const auto *nalPtr = reinterpret_cast<const uint8_t *>(streamBuf.constData() + offset + 4);
            QImage frameImg;
            const bool decoded = decoder.decode(nalPtr, static_cast<int>(len), frameImg);
            offset += 4 + static_cast<qsizetype>(len);
            if (offset > 256 * 1024 || offset == streamBuf.size()) {
                streamBuf.remove(0, offset);
                offset = 0;
            }

            if (decoded && !frameImg.isNull() && pendingGui->load() < 2) {
                pendingGui->fetch_add(1);
                const int fw = frameImg.width();
                const int fh = frameImg.height();
                QMetaObject::invokeMethod(this, [this, frameImg, fw, fh, pendingGui]() {
                    emit frameImageReceived(frameImg);
                    emit frameDecoded(fw, fh);
                    pendingGui->fetch_sub(1);
                }, Qt::QueuedConnection);
            }
        }

        socket.abort();
        qInfo() << "H.264 screen stream worker ended";
        return;
    }

    QByteArray buf(kTcpChunkSize, Qt::Uninitialized);
    QElapsedTimer speedTimer;
    speedTimer.start();
    qint64 transferred = 0;
    qint64 lastEmitMs = 0;
    qint64 lastEmitBytes = 0;
    double smoothedBytesPerSec = 0.0;

    auto emitProgress = [&](bool force) {
        const qint64 elapsedMs = speedTimer.elapsed();
        const qint64 dtMs = elapsedMs - lastEmitMs;
        if (!force && dtMs < kProgressEmitIntervalMs)
            return;

        if (dtMs >= 10) {
            const double instBps = (static_cast<double>(transferred - lastEmitBytes) * 1000.0)
                                   / static_cast<double>(dtMs);
            smoothedBytesPerSec = smoothedBytesPerSec > 0.0
                ? (smoothedBytesPerSec * 0.65 + instBps * 0.35)
                : instBps;
            lastEmitMs = elapsedMs;
            lastEmitBytes = transferred;
        }

        const qint64 sentNow = transferred;
        const double bpsNow = smoothedBytesPerSec;
        QMetaObject::invokeMethod(this, [this, info, sentNow, bpsNow]() {
            switch (info.kind) {
            case TcpKind::UploadToPhone:
                emit uploadProgress(info.name, sentNow, info.totalSize, bpsNow);
                break;
            case TcpKind::PushFromPhone:
                emit incomingPushProgress(info.name, sentNow, info.totalSize,
                                          info.batchIndex, info.batchTotal, bpsNow);
                break;
            case TcpKind::FetchFromPhone:
                emit fileProgress(info.remotePath, sentNow, info.totalSize, bpsNow);
                break;
            case TcpKind::ScreenStream:
                break;
            }
        }, Qt::QueuedConnection);
    };

    auto postError = [&](const QString &msg) {
        if (cancelFlag->load())
            return;
        QMetaObject::invokeMethod(this, [this, msg]() {
            emit errorOccurred(msg);
        }, Qt::QueuedConnection);
    };

    if (info.kind == TcpKind::UploadToPhone) {
        struct ActiveUploadGuard {
            std::atomic<int> &counter;
            explicit ActiveUploadGuard(std::atomic<int> &c) : counter(c) { counter.fetch_add(1); }
            ~ActiveUploadGuard() { counter.fetch_sub(1); }
        } guard(m_activeUploadCount);

        QFile file(info.localPath);
        if (!file.open(QIODevice::ReadOnly)) {
            socket.abort();
            postError(QStringLiteral("Could not open \"%1\": %2").arg(info.name, file.errorString()));
            return;
        }

        emitProgress(true);
        while (!file.atEnd()) {
            if (cancelFlag->load() || socket.state() != QAbstractSocket::ConnectedState) {
                socket.abort();
                postError(QStringLiteral("Transfer interrupted for \"%1\".").arg(info.name));
                return;
            }

            const qint64 n = file.read(buf.data(), buf.size());
            if (n < 0) {
                socket.abort();
                postError(QStringLiteral("Read error during upload: %1").arg(file.errorString()));
                return;
            }
            if (n == 0)
                break;

            qint64 off = 0;
            while (off < n) {
                const qint64 w = socket.write(buf.constData() + off, n - off);
                if (w < 0) {
                    socket.abort();
                    postError(QStringLiteral("Send error during upload: %1").arg(socket.errorString()));
                    return;
                }
                off += w;
            }

            transferred += n;
            while (socket.bytesToWrite() >= kMaxTcpBufferedBytes) {
                if (cancelFlag->load() || socket.state() != QAbstractSocket::ConnectedState) {
                    socket.abort();
                    postError(QStringLiteral("Transfer interrupted for \"%1\".").arg(info.name));
                    return;
                }
                socket.waitForBytesWritten(250);
            }
            emitProgress(false);
        }

        while (socket.bytesToWrite() > 0 && socket.state() == QAbstractSocket::ConnectedState) {
            if (cancelFlag->load()) {
                socket.abort();
                return;
            }
            socket.waitForBytesWritten(250);
        }

        emitProgress(true);
        const double sec = qMax(0.001, speedTimer.elapsed() / 1000.0);
        const double mb = transferred / (1024.0 * 1024.0);
        qInfo().noquote() << QStringLiteral("TCP upload finished: %1 (%2 MB in %3 s, %4 MB/s)")
                                 .arg(info.name)
                                 .arg(mb, 0, 'f', 1)
                                 .arg(sec, 0, 'f', 2)
                                 .arg(mb / sec, 0, 'f', 1);

        file.close();
        socket.disconnectFromHost();
        if (socket.state() != QAbstractSocket::UnconnectedState)
            socket.waitForDisconnected(5000);
        return;
    }

    // Incoming stream (PushFromPhone or FetchFromPhone)
    QFile file(info.localPath);
    if (!file.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        socket.abort();
        postError(QStringLiteral("Could not create \"%1\": %2").arg(info.name, file.errorString()));
        return;
    }

    if (!trailing.isEmpty()) {
        if (file.write(trailing) != trailing.size()) {
            file.close();
            QFile::remove(info.localPath);
            socket.abort();
            postError(QStringLiteral("Write failed for \"%1\": %2").arg(info.name, file.errorString()));
            return;
        }
        transferred += trailing.size();
    }
    emitProgress(true);

    while (true) {
        while (socket.bytesAvailable() > 0) {
            const qint64 n = socket.read(buf.data(), buf.size());
            if (n <= 0)
                break;
            if (file.write(buf.constData(), n) != n) {
                file.close();
                QFile::remove(info.localPath);
                socket.abort();
                postError(QStringLiteral("Write failed for \"%1\": %2").arg(info.name, file.errorString()));
                return;
            }
            transferred += n;
            emitProgress(false);
        }

        if (cancelFlag->load()) {
            file.close();
            QFile::remove(info.localPath);
            socket.abort();
            return;
        }
        if (socket.state() != QAbstractSocket::ConnectedState)
            break;
        socket.waitForReadyRead(250);
    }

    // Final drain after disconnect
    while (socket.bytesAvailable() > 0) {
        const qint64 n = socket.read(buf.data(), buf.size());
        if (n <= 0)
            break;
        if (file.write(buf.constData(), n) != n) {
            file.close();
            QFile::remove(info.localPath);
            postError(QStringLiteral("Write failed for \"%1\": %2").arg(info.name, file.errorString()));
            return;
        }
        transferred += n;
    }

    file.flush();
    file.close();

    const bool complete = !cancelFlag->load() && (info.totalSize <= 0 || transferred >= info.totalSize);
    if (!complete) {
        QFile::remove(info.localPath);
        postError(QStringLiteral("Transfer interrupted for \"%1\".").arg(info.name));
        return;
    }

    emitProgress(true);
    const double sec = qMax(0.001, speedTimer.elapsed() / 1000.0);
    const double mb = transferred / (1024.0 * 1024.0);
    qInfo().noquote() << QStringLiteral("TCP receive finished: %1 (%2 MB in %3 s, %4 MB/s)")
                             .arg(info.name)
                             .arg(mb, 0, 'f', 1)
                             .arg(sec, 0, 'f', 2)
                             .arg(mb / sec, 0, 'f', 1);

    if (info.kind == TcpKind::PushFromPhone) {
        if (QFile::rename(info.localPath, info.finalPath)) {
            const QString savedName = QFileInfo(info.finalPath).fileName();
            QMetaObject::invokeMethod(this, [this, info, savedName]() {
                send({
                    {"type", "tcp_push_ack"},
                    {"transferId", info.id},
                    {"name", savedName},
                });
                emit tcpPushFinished(savedName, info.finalPath, info.batchIndex, info.batchTotal);
            }, Qt::QueuedConnection);
        } else {
            QFile::remove(info.localPath);
            postError(QStringLiteral("Could not finalize \"%1\" in Downloads.").arg(info.name));
        }
    } else {
        const qint64 finalBytes = transferred;
        QMetaObject::invokeMethod(this, [this, info, finalBytes]() {
            emit fileTransferComplete(info.remotePath, info.name, finalBytes, info.localPath);
        }, Qt::QueuedConnection);
    }
}

void TowerServer::cancelAllTransfers()
{
    cancelScreenStream();
    {
        QMutexLocker locker(&m_pendingMutex);
        m_pendingTcp.clear();
    }
    for (const auto &w : m_tcpWorkers) {
        if (w.cancelFlag)
            w.cancelFlag->store(true);
    }
}

void TowerServer::forgetTrustedDevice()
{
    m_trustedKey.clear();
    m_trustedDevice.clear();
    QSettings settings;
    settings.remove(QStringLiteral("trusted/key"));
    settings.remove(QStringLiteral("trusted/device"));
    emit trustedDeviceChanged();
    if (m_activeSocket) {
        sever();
    }
}

void TowerServer::setStatus(Status status)
{
    if (m_status == status)
        return;
    m_status = status;
    emit statusChanged();
}
