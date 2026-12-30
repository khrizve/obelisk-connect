#pragma once

#include <QObject>
#include <QVariantList>

class TowerServer;

class ClipboardController : public QObject
{
    Q_OBJECT

    Q_PROPERTY(bool autoSync READ autoSync WRITE setAutoSync NOTIFY autoSyncChanged)
    Q_PROPERTY(QVariantList history READ history NOTIFY historyChanged)
    Q_PROPERTY(QString statusMessage READ statusMessage NOTIFY statusMessageChanged)

public:
    explicit ClipboardController(TowerServer *server, QObject *parent = nullptr);

    bool autoSync() const { return m_autoSync; }
    void setAutoSync(bool enabled);

    QVariantList history() const { return m_history; }
    QString statusMessage() const { return m_statusMessage; }

public slots:
    void sendText(const QString &text);
    void sendCurrentClipboard();
    void copyToLocal(const QString &text);
    void clearHistory();

signals:
    void autoSyncChanged();
    void historyChanged();
    void statusMessageChanged();
    void receivedFromPhone(const QString &text);

private slots:
    void onLocalClipboardChanged();
    void onRemoteClipboardReceived(const QString &text);

private:
    void prependHistory(const QString &text, const QString &from);
    void setStatusMessage(const QString &message);

    TowerServer *m_server = nullptr;
    bool m_autoSync = true;
    bool m_suppressLocalChange = false;
    QString m_lastSyncedText;
    QVariantList m_history;
    QString m_statusMessage;
};
