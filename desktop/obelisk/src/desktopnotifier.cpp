#include "desktopnotifier.h"

#include <QDesktopServices>
#include <QPainter>
#include <QPixmap>
#include <QProcess>
#include <QStandardPaths>
#include <QTimer>
#include <QUrl>
#include <QVariantMap>
#include <QWindow>

#if defined(Q_OS_LINUX) && defined(OBELISK_HAS_QT_DBUS)
#include <QDBusConnection>
#include <QDBusConnectionInterface>
#include <QDBusInterface>
#include <QDBusReply>
#endif

DesktopNotifier::DesktopNotifier(QObject *parent)
    : QObject(parent)
{
    if (QSystemTrayIcon::isSystemTrayAvailable()) {
        m_tray = new QSystemTrayIcon(buildTrayIcon(), this);
        m_tray->setToolTip(QStringLiteral("Obelisk"));
        m_tray->setVisible(true);
    }
    recheckBackend();
}

QIcon DesktopNotifier::buildTrayIcon()
{
    QPixmap pixmap(32, 32);
    pixmap.fill(Qt::transparent);
    QPainter painter(&pixmap);
    painter.setRenderHint(QPainter::Antialiasing);
    painter.setPen(Qt::NoPen);
    painter.setBrush(QColor("#D4AF37")); // Theme.gold
    painter.drawEllipse(2, 2, 28, 28);
    painter.setPen(QColor("#0A0912")); // Theme.voidColor
    QFont font = painter.font();
    font.setBold(true);
    font.setPixelSize(16);
    painter.setFont(font);
    painter.drawText(pixmap.rect(), Qt::AlignCenter, QStringLiteral("O"));
    painter.end();
    return QIcon(pixmap);
}

void DesktopNotifier::attachWindow(QWindow *window)
{
    m_window = window;
}

bool DesktopNotifier::shouldPop() const
{
    if (!m_window)
        return true;
    return !m_window->isActive() || (m_window->windowState() & Qt::WindowMinimized) != 0;
}

void DesktopNotifier::recheckBackend()
{
    bool available = false;
    m_missingBackendTitle.clear();
    m_missingBackendMessage.clear();
    m_missingPackageName.clear();
    m_installCommand.clear();
    m_installActionLabel.clear();
    m_installProgram.clear();
    m_installArgs.clear();
    m_canAutoInstall = false;

#if defined(Q_OS_LINUX)
    bool dbusReady = false;
#if defined(OBELISK_HAS_QT_DBUS)
    if (auto *iface = QDBusConnection::sessionBus().interface()) {
        const QString service = QStringLiteral("org.freedesktop.Notifications");
        const bool registered = iface->isServiceRegistered(service);
        const bool activatable = iface->activatableServiceNames().value().contains(service);
        dbusReady = registered || activatable;
    }
#endif
    const bool trayReady = QSystemTrayIcon::isSystemTrayAvailable();
    available = dbusReady || trayReady;

    if (trayReady && !m_tray) {
        m_tray = new QSystemTrayIcon(buildTrayIcon(), this);
        m_tray->setToolTip(QStringLiteral("Obelisk"));
        m_tray->setVisible(true);
    }

    if (!available) {
        m_missingBackendTitle = QStringLiteral("Desktop Notification Service Missing");
        m_missingPackageName = QStringLiteral("dunst");
        m_installActionLabel = QStringLiteral("Install dunst");

        const QString pkexec = QStandardPaths::findExecutable(QStringLiteral("pkexec"));
        const QString aptGet = QStandardPaths::findExecutable(QStringLiteral("apt-get"));
        const QString dnf = QStandardPaths::findExecutable(QStringLiteral("dnf"));
        const QString pacman = QStandardPaths::findExecutable(QStringLiteral("pacman"));
        const QString zypper = QStandardPaths::findExecutable(QStringLiteral("zypper"));

        if (!aptGet.isEmpty()) {
            m_installCommand = QStringLiteral("sudo apt-get install -y dunst");
            m_installProgram = pkexec;
            m_installArgs = {aptGet, QStringLiteral("install"), QStringLiteral("-y"), QStringLiteral("dunst")};
        } else if (!dnf.isEmpty()) {
            m_installCommand = QStringLiteral("sudo dnf install -y dunst");
            m_installProgram = pkexec;
            m_installArgs = {dnf, QStringLiteral("install"), QStringLiteral("-y"), QStringLiteral("dunst")};
        } else if (!pacman.isEmpty()) {
            m_installCommand = QStringLiteral("sudo pacman -S --noconfirm dunst");
            m_installProgram = pkexec;
            m_installArgs = {pacman, QStringLiteral("-S"), QStringLiteral("--noconfirm"), QStringLiteral("dunst")};
        } else if (!zypper.isEmpty()) {
            m_installCommand = QStringLiteral("sudo zypper install -y dunst");
            m_installProgram = pkexec;
            m_installArgs = {zypper, QStringLiteral("install"), QStringLiteral("-y"), QStringLiteral("dunst")};
        } else {
            m_installCommand = QStringLiteral("Install 'dunst' using your distribution's package manager.");
        }

        m_canAutoInstall = !m_installProgram.isEmpty() && !m_installArgs.isEmpty();
        m_missingBackendMessage = QStringLiteral(
            "No notification daemon (org.freedesktop.Notifications) or system tray was detected on this desktop. "
            "Install '%1' to receive call and notification popups while Obelisk is minimized.")
            .arg(m_missingPackageName);
    }
#elif defined(Q_OS_WIN)
    available = QSystemTrayIcon::isSystemTrayAvailable();
    if (!available) {
        m_missingBackendTitle = QStringLiteral("Windows Notifications Unavailable");
        m_missingPackageName = QStringLiteral("Windows Notifications");
        m_installCommand = QStringLiteral("ms-settings:notifications");
        m_installActionLabel = QStringLiteral("Open Notification Settings");
        m_canAutoInstall = true;
        m_missingBackendMessage = QStringLiteral(
            "No extra package is required on Windows, but the system tray / toast notification service "
            "appears disabled. Enable notifications for Obelisk in Windows Settings.");
    }
#elif defined(Q_OS_MACOS)
    available = QSystemTrayIcon::isSystemTrayAvailable();
    if (!available) {
        m_missingBackendTitle = QStringLiteral("macOS Notification Center Unavailable");
        m_missingPackageName = QStringLiteral("macOS Notification Center");
        m_installCommand = QStringLiteral("x-apple.systempreferences:com.apple.preference.notifications");
        m_installActionLabel = QStringLiteral("Open Notification Settings");
        m_canAutoInstall = true;
        m_missingBackendMessage = QStringLiteral(
            "No extra package is required on macOS, but the system tray / Notification Center service "
            "appears unavailable. Allow notifications for Obelisk in System Settings.");
    }
#else
    available = QSystemTrayIcon::isSystemTrayAvailable();
    if (!available) {
        m_missingBackendTitle = QStringLiteral("Notification Backend Unavailable");
        m_missingPackageName = QStringLiteral("dunst");
        m_installCommand = QStringLiteral("Install a FreeDesktop notification daemon (e.g. dunst).");
        m_installActionLabel = QStringLiteral("Re-check");
        m_canAutoInstall = false;
        m_missingBackendMessage = QStringLiteral(
            "No system notification backend was detected. Install a notification daemon to show popups "
            "while Obelisk is minimized.");
    }
#endif

    m_backendAvailable = available;
    emit backendStateChanged();
}

void DesktopNotifier::installMissingBackend()
{
#if defined(Q_OS_WIN) || defined(Q_OS_MACOS)
    if (!m_installCommand.isEmpty()) {
        QDesktopServices::openUrl(QUrl(m_installCommand));
        m_installStatus = QStringLiteral("Opened system notification settings.");
        emit installStateChanged();
    }
    return;
#elif defined(Q_OS_LINUX)
    if (m_installing)
        return;
    if (!m_canAutoInstall) {
        m_installStatus = QStringLiteral("Automatic install unavailable. Run the command above in a terminal.");
        emit installStateChanged();
        return;
    }

    m_installing = true;
    m_installStatus = QStringLiteral("Requesting permission to install %1…").arg(m_missingPackageName);
    emit installStateChanged();

    if (m_installProcess) {
        m_installProcess->deleteLater();
        m_installProcess = nullptr;
    }

    auto *proc = new QProcess(this);
    m_installProcess = proc;

    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished), this,
            [this, proc](int exitCode, QProcess::ExitStatus exitStatus) {
                m_installing = false;
                if (exitStatus == QProcess::NormalExit && exitCode == 0) {
                    m_installStatus = QStringLiteral("Installed %1. Starting notification daemon…").arg(m_missingPackageName);
                    emit installStateChanged();
                    QProcess::startDetached(QStringLiteral("dunst"), {});
                    QTimer::singleShot(700, this, [this] {
                        recheckBackend();
                        if (!m_backendAvailable) {
                            m_installStatus = QStringLiteral("Installed %1, but it is not running yet. Log out and back in or run 'dunst &'.").arg(m_missingPackageName);
                        } else {
                            m_installStatus.clear();
                        }
                        emit installStateChanged();
                    });
                } else if (exitCode == 126 || exitCode == 127) {
                    m_installStatus = QStringLiteral("Installation canceled or administrator permission denied.");
                    emit installStateChanged();
                } else {
                    const QString err = QString::fromUtf8(proc->readAllStandardError()).trimmed();
                    m_installStatus = err.isEmpty()
                        ? QStringLiteral("Installation failed (exit code %1). Try running the command in a terminal.").arg(exitCode)
                        : err.left(180);
                    emit installStateChanged();
                }
                proc->deleteLater();
                if (m_installProcess == proc)
                    m_installProcess = nullptr;
            });

    connect(proc, &QProcess::errorOccurred, this, [this, proc](QProcess::ProcessError) {
        m_installing = false;
        m_installStatus = QStringLiteral("Could not launch installer. Run the command above in a terminal.");
        emit installStateChanged();
        proc->deleteLater();
        if (m_installProcess == proc)
            m_installProcess = nullptr;
    });

    proc->start(m_installProgram, m_installArgs);
#else
    recheckBackend();
#endif
}

void DesktopNotifier::notify(const QString &title, const QString &body, bool urgent)
{
    if (!shouldPop())
        return;

#if defined(Q_OS_LINUX)
    if (sendViaDBus(title, body, urgent))
        return;
    if (sendViaNotifySend(title, body, urgent))
        return;
#endif

    if (m_tray && m_tray->isVisible()) {
        m_tray->showMessage(title, body, QSystemTrayIcon::Information, urgent ? 10000 : 5000);
    }
}

bool DesktopNotifier::sendViaDBus(const QString &title, const QString &body, bool urgent)
{
#if defined(Q_OS_LINUX) && defined(OBELISK_HAS_QT_DBUS)
    QDBusInterface iface(
        QStringLiteral("org.freedesktop.Notifications"),
        QStringLiteral("/org/freedesktop/Notifications"),
        QStringLiteral("org.freedesktop.Notifications"),
        QDBusConnection::sessionBus());
    if (!iface.isValid())
        return false;

    const QVariantMap hints{
        {QStringLiteral("urgency"), QVariant::fromValue<uchar>(urgent ? 2 : 1)},
        {QStringLiteral("desktop-entry"), QStringLiteral("obelisk")},
    };

    const QList<QVariant> args{
        QStringLiteral("Obelisk"),
        static_cast<quint32>(0),
        urgent ? QStringLiteral("call-start") : QStringLiteral("dialog-information"),
        title,
        body,
        QStringList{},
        hints,
        urgent ? 10000 : 5000,
    };

    const QDBusReply<quint32> reply = iface.callWithArgumentList(QDBus::Block, QStringLiteral("Notify"), args);
    return reply.isValid();
#else
    Q_UNUSED(title);
    Q_UNUSED(body);
    Q_UNUSED(urgent);
    return false;
#endif
}

bool DesktopNotifier::sendViaNotifySend(const QString &title, const QString &body, bool urgent)
{
#if defined(Q_OS_LINUX)
    const QString exe = QStandardPaths::findExecutable(QStringLiteral("notify-send"));
    if (exe.isEmpty())
        return false;
    const QStringList args{
        QStringLiteral("-a"), QStringLiteral("Obelisk"),
        QStringLiteral("-u"), urgent ? QStringLiteral("critical") : QStringLiteral("normal"),
        QStringLiteral("-t"), QString::number(urgent ? 10000 : 5000),
        title,
        body,
    };
    return QProcess::startDetached(exe, args);
#else
    Q_UNUSED(title);
    Q_UNUSED(body);
    Q_UNUSED(urgent);
    return false;
#endif
}
