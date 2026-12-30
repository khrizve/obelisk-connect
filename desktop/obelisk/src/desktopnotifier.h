#pragma once

#include <QObject>
#include <QPointer>
#include <QStringList>
#include <QSystemTrayIcon>

class QProcess;
class QWindow;

/// Cross-platform native desktop notification delivery:
/// - Linux: uses org.freedesktop.Notifications via Qt6::DBus (works on GNOME,
///   KDE, XFCE, Sway, Hyprland, etc. even when no legacy system tray exists),
///   falling back to notify-send or QSystemTrayIcon.
/// - Windows & macOS: uses QSystemTrayIcon::showMessage (native Toasts /
///   Notification Center, zero extra packages required).
///
/// Also exposes backend availability to QML so Obelisk can show an in-app
/// popup with the relevant package/settings action when missing.
class DesktopNotifier : public QObject
{
    Q_OBJECT
    Q_PROPERTY(bool notificationBackendAvailable READ notificationBackendAvailable NOTIFY backendStateChanged)
    Q_PROPERTY(QString missingBackendTitle READ missingBackendTitle NOTIFY backendStateChanged)
    Q_PROPERTY(QString missingBackendMessage READ missingBackendMessage NOTIFY backendStateChanged)
    Q_PROPERTY(QString missingPackageName READ missingPackageName NOTIFY backendStateChanged)
    Q_PROPERTY(QString installCommand READ installCommand NOTIFY backendStateChanged)
    Q_PROPERTY(QString installActionLabel READ installActionLabel NOTIFY backendStateChanged)
    Q_PROPERTY(bool canAutoInstall READ canAutoInstall NOTIFY backendStateChanged)
    Q_PROPERTY(bool installing READ installing NOTIFY installStateChanged)
    Q_PROPERTY(QString installStatus READ installStatus NOTIFY installStateChanged)

public:
    explicit DesktopNotifier(QObject *parent = nullptr);

    void attachWindow(QWindow *window);

    bool notificationBackendAvailable() const { return m_backendAvailable; }
    QString missingBackendTitle() const { return m_missingBackendTitle; }
    QString missingBackendMessage() const { return m_missingBackendMessage; }
    QString missingPackageName() const { return m_missingPackageName; }
    QString installCommand() const { return m_installCommand; }
    QString installActionLabel() const { return m_installActionLabel; }
    bool canAutoInstall() const { return m_canAutoInstall; }
    bool installing() const { return m_installing; }
    QString installStatus() const { return m_installStatus; }

public slots:
    void notify(const QString &title, const QString &body, bool urgent = false);
    Q_INVOKABLE void recheckBackend();
    Q_INVOKABLE void installMissingBackend();

signals:
    void backendStateChanged();
    void installStateChanged();

private:
    bool shouldPop() const;
    bool sendViaDBus(const QString &title, const QString &body, bool urgent);
    bool sendViaNotifySend(const QString &title, const QString &body, bool urgent);
    static QIcon buildTrayIcon();

    QSystemTrayIcon *m_tray = nullptr;
    QPointer<QWindow> m_window;
    QProcess *m_installProcess = nullptr;

    bool m_backendAvailable = true;
    QString m_missingBackendTitle;
    QString m_missingBackendMessage;
    QString m_missingPackageName;
    QString m_installCommand;
    QString m_installActionLabel;
    bool m_canAutoInstall = false;
    bool m_installing = false;
    QString m_installStatus;

    QString m_installProgram;
    QStringList m_installArgs;
};
