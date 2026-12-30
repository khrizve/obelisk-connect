#include "clipboardcontroller.h"
#include "towerserver.h"

#include <QClipboard>
#include <QDateTime>
#include <QGuiApplication>
#include <QSettings>
#include <QVariantMap>

namespace {
constexpr int kMaxClipboardHistory = 30;
}

ClipboardController::ClipboardController(TowerServer *server, QObject *parent)
    : QObject(parent)
    , m_server(server)
{
    QSettings settings;
    m_autoSync = settings.value(QStringLiteral("clipboard/autoSync"), true).toBool();

    if (auto *clipboard = QGuiApplication::clipboard()) {
        connect(clipboard, &QClipboard::dataChanged, this, &ClipboardController::onLocalClipboardChanged);
    }
    connect(m_server, &TowerServer::clipboardReceived, this, &ClipboardController::onRemoteClipboardReceived);
}

void ClipboardController::setAutoSync(bool enabled)
{
    if (m_autoSync == enabled)
        return;
    m_autoSync = enabled;
    QSettings settings;
    settings.setValue(QStringLiteral("clipboard/autoSync"), m_autoSync);
    emit autoSyncChanged();
    setStatusMessage(enabled ? QStringLiteral("Auto-sync enabled (PC \u2192 Phone).")
                             : QStringLiteral("Auto-sync paused."));
}

void ClipboardController::sendText(const QString &text)
{
    if (text.isEmpty())
        return;
    if (!m_server->isBound()) {
        setStatusMessage(QStringLiteral("Connect a phone first to beam clipboard text."));
        return;
    }
    m_lastSyncedText = text;
    m_server->sendClipboard(text);
    prependHistory(text, QStringLiteral("pc"));
    setStatusMessage(QStringLiteral("Beamed to phone."));
}

void ClipboardController::sendCurrentClipboard()
{
    auto *clipboard = QGuiApplication::clipboard();
    const QString text = clipboard ? clipboard->text() : QString();
    if (text.isEmpty()) {
        setStatusMessage(QStringLiteral("PC clipboard is empty."));
        return;
    }
    sendText(text);
}

void ClipboardController::copyToLocal(const QString &text)
{
    if (text.isEmpty())
        return;
    m_lastSyncedText = text;
    m_suppressLocalChange = true;
    if (auto *clipboard = QGuiApplication::clipboard()) {
        clipboard->setText(text);
    }
    m_suppressLocalChange = false;
    setStatusMessage(QStringLiteral("Copied to PC clipboard."));
}

void ClipboardController::clearHistory()
{
    if (m_history.isEmpty())
        return;
    m_history.clear();
    emit historyChanged();
    setStatusMessage(QStringLiteral("History cleared."));
}

void ClipboardController::onLocalClipboardChanged()
{
    if (m_suppressLocalChange || !m_autoSync || !m_server->isBound())
        return;
    auto *clipboard = QGuiApplication::clipboard();
    if (!clipboard)
        return;
    const QString text = clipboard->text();
    if (text.isEmpty() || text == m_lastSyncedText)
        return;
    m_lastSyncedText = text;
    m_server->sendClipboard(text);
    prependHistory(text, QStringLiteral("pc"));
    setStatusMessage(QStringLiteral("Synced PC clipboard \u2192 Phone."));
}

void ClipboardController::onRemoteClipboardReceived(const QString &text)
{
    if (text.isEmpty())
        return;
    m_lastSyncedText = text;
    m_suppressLocalChange = true;
    if (auto *clipboard = QGuiApplication::clipboard()) {
        clipboard->setText(text);
    }
    m_suppressLocalChange = false;
    prependHistory(text, QStringLiteral("phone"));
    setStatusMessage(QStringLiteral("Received clipboard from phone."));
    emit receivedFromPhone(text);
}

void ClipboardController::prependHistory(const QString &text, const QString &from)
{
    QVariantMap item;
    item.insert(QStringLiteral("text"), text);
    item.insert(QStringLiteral("from"), from);
    item.insert(QStringLiteral("time"), QDateTime::currentDateTime().toString(QStringLiteral("hh:mm:ss")));

    m_history.prepend(item);
    while (m_history.size() > kMaxClipboardHistory)
        m_history.removeLast();
    emit historyChanged();
}

void ClipboardController::setStatusMessage(const QString &message)
{
    if (m_statusMessage == message)
        return;
    m_statusMessage = message;
    emit statusMessageChanged();
}
