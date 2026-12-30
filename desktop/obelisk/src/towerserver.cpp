#include "towerserver.h"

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

namespace {
constexpr qint64 kUploadChunkSize = 256 * 1024;
constexpr qint64 kMaxUploadBufferedBytes = 2 * 1024 * 1024;
}

TowerServer::TowerServer(QObject *parent)
    : QObject(parent)
    , m_server(new QWebSocketServer(QStringLiteral("Obelisk"),
                                     QWebSocketServer::NonSecureMode, this))
    , m_tokenTimer(new QTimer(this))
    , m_uploadTimer(new QTimer(this))
{
    QSettings settings;
    m_trustedKey = settings.value(QStringLiteral("trusted/key")).toString();
    m_trustedDevice = settings.value(QStringLiteral("trusted/device")).toString();

    connect(m_server, &QWebSocketServer::newConnection, this, &TowerServer::onNewConnection);

    m_tokenTimer->setInterval(kTokenLifetimeMs);
    connect(m_tokenTimer, &QTimer::timeout, this, [this] {
        if (!isBound())
            rotateToken();
    });

    m_uploadTimer->setInterval(5);
    connect(m_uploadTimer, &QTimer::timeout, this, &TowerServer::pumpUpload);
}

TowerServer::~TowerServer()
{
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

    setStatus(Waiting);
    startTokenRotation();
}

QString TowerServer::resolveLocalIp()
{
    const auto interfaces = QNetworkInterface::allAddresses();
    for (const QHostAddress &addr : interfaces) {
        if (addr.protocol() == QAbstractSocket::IPv4Protocol && !addr.isLoopback())
            return addr.toString();
    }
    return QStringLiteral("127.0.0.1");
}

void TowerServer::startTokenRotation()
{
    rotateToken();
    m_tokenTimer->start();
}

void TowerServer::rotateToken()
{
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
    } else if (type == QLatin1String("clipboard")) {
        emit clipboardReceived(json.value("text").toString());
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
        emit fileProgress(path, 0, size);
        if (path.startsWith(QLatin1String("push://"))) {
            emit incomingPushProgress(transfer.name, 0, size, transfer.batchIndex, transfer.batchTotal);
        }
    } else if (type == QLatin1String("file_chunk")) {
        const QString path = json.value("path").toString();
        auto it = m_transfers.find(path);
        if (it == m_transfers.end())
            return; // meta never arrived; drop stray chunk, same as the Dart guard
        const QByteArray bytes = QByteArray::fromBase64(json.value("data").toString().toUtf8());
        it->buffer.append(bytes);
        it->received += bytes.size();
        emit fileProgress(path, it->received, it->totalSize);
        if (path.startsWith(QLatin1String("push://"))) {
            emit incomingPushProgress(it->name, it->received, it->totalSize, it->batchIndex, it->batchTotal);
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
        cancelUpload();
        m_activeSocket = nullptr;
        m_transfers.clear();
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

void TowerServer::startScreen() { send({{"type", "start_screen"}}); }
void TowerServer::stopScreen() { send({{"type", "stop_screen"}}); }

void TowerServer::listDir(const QString &path) { send({{"type", "list_dir"}, {"path", path}}); }
void TowerServer::getFile(const QString &path) { send({{"type", "get_file"}, {"path", path}}); }
void TowerServer::getThumbnail(const QString &path) { send({{"type", "get_thumbnail"}, {"path", path}}); }

void TowerServer::sever()
{
    cancelUpload();
    if (m_activeSocket) {
        m_activeSocket->close();
        m_activeSocket = nullptr;
    }
    m_transfers.clear();
    if (!m_deviceName.isEmpty()) {
        m_deviceName.clear();
        emit deviceNameChanged();
    }
    setStatus(Disconnected);
    startTokenRotation();
}

void TowerServer::sendClipboard(const QString &text)
{
    if (!m_activeSocket)
        return;
    send({{"type", "clipboard"}, {"text", text}});
}

void TowerServer::uploadFile(const QString &localFilePath, const QString &remoteDir, int batchIndex, int batchTotal)
{
    if (!m_activeSocket) {
        emit errorOccurred(QStringLiteral("No phone is connected."));
        return;
    }
    if (m_uploadingActive) {
        emit errorOccurred(QStringLiteral("Another upload is already in progress."));
        return;
    }
    QFileInfo info(localFilePath);
    if (!info.exists() || !info.isFile()) {
        emit errorOccurred(QStringLiteral("File not found: %1").arg(localFilePath));
        return;
    }

    m_upload.file.setFileName(localFilePath);
    if (!m_upload.file.open(QIODevice::ReadOnly)) {
        emit errorOccurred(QStringLiteral("Could not open \"%1\": %2").arg(info.fileName(), m_upload.file.errorString()));
        return;
    }

    m_upload.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
    m_upload.dir = remoteDir;
    m_upload.name = info.fileName();
    m_upload.totalSize = info.size();
    m_upload.sent = 0;
    m_upload.chunkIndex = 0;
    m_uploadingActive = true;

    send({
        {"type", "upload_meta"},
        {"transferId", m_upload.id},
        {"dir", m_upload.dir},
        {"name", m_upload.name},
        {"size", m_upload.totalSize},
        {"batchIndex", qMax(1, batchIndex)},
        {"batchTotal", qMax(1, batchTotal)},
    });
    emit uploadProgress(m_upload.name, 0, m_upload.totalSize);
    m_uploadTimer->start();
}

void TowerServer::pumpUpload()
{
    if (!m_uploadingActive || !m_activeSocket) {
        cancelUpload();
        return;
    }
    if (m_activeSocket->bytesToWrite() > kMaxUploadBufferedBytes)
        return;

    const QByteArray chunk = m_upload.file.read(kUploadChunkSize);
    if (!chunk.isEmpty()) {
        send({
            {"type", "upload_chunk"},
            {"transferId", m_upload.id},
            {"index", m_upload.chunkIndex++},
            {"data", QString::fromLatin1(chunk.toBase64())},
        });
        m_upload.sent += chunk.size();
        emit uploadProgress(m_upload.name, m_upload.sent, m_upload.totalSize);
        return;
    }

    if (m_upload.file.atEnd()) {
        const QString id = m_upload.id;
        m_uploadTimer->stop();
        m_upload.file.close();
        m_uploadingActive = false;
        send({{"type", "upload_complete"}, {"transferId", id}});
    } else {
        const QString err = m_upload.file.errorString();
        cancelUpload();
        emit errorOccurred(QStringLiteral("Read error during upload: %1").arg(err));
    }
}

void TowerServer::cancelUpload()
{
    m_uploadTimer->stop();
    if (m_upload.file.isOpen())
        m_upload.file.close();
    m_uploadingActive = false;
    m_upload.id.clear();
    m_upload.dir.clear();
    m_upload.name.clear();
    m_upload.totalSize = 0;
    m_upload.sent = 0;
    m_upload.chunkIndex = 0;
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
