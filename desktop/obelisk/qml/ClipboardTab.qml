import QtQuick
import QtQuick.Controls
import Obelisk

Column {
    id: root
    spacing: 0

    // --- Header bar ---------------------------------------------------
    Rectangle {
        width: root.width
        height: 56
        color: Theme.abyss

        Rectangle {
            anchors.bottom: parent.bottom
            width: parent.width
            height: 1
            color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.4)
        }

        Row {
            anchors.verticalCenter: parent.verticalCenter
            anchors.left: parent.left
            anchors.leftMargin: 16
            spacing: 10

            Rectangle {
                width: 32; height: 32; radius: 8
                color: Theme.panelAlt
                anchors.verticalCenter: parent.verticalCenter
                Text { anchors.centerIn: parent; text: "\uD83D\uDCCB"; font.pixelSize: 14 }
            }

            Text {
                anchors.verticalCenter: parent.verticalCenter
                text: "Clipboard"
                color: Theme.textPrimary
                font.bold: true
                font.pixelSize: 16
                font.family: Theme.bodyFont
            }
        }

        Row {
            anchors.verticalCenter: parent.verticalCenter
            anchors.right: parent.right
            anchors.rightMargin: 16
            spacing: 10

            // Auto-sync toggle pill
            Rectangle {
                height: 32
                width: autoRow.implicitWidth + 22
                radius: 16
                anchors.verticalCenter: parent.verticalCenter
                color: clipboardController.autoSync
                       ? Qt.rgba(Theme.success.r, Theme.success.g, Theme.success.b, 0.16)
                       : Theme.panel
                border.width: 1
                border.color: clipboardController.autoSync
                              ? Qt.rgba(Theme.success.r, Theme.success.g, Theme.success.b, 0.55)
                              : Theme.panelBorder

                Row {
                    id: autoRow
                    anchors.centerIn: parent
                    spacing: 6
                    Rectangle {
                        width: 7; height: 7; radius: 3.5
                        anchors.verticalCenter: parent.verticalCenter
                        color: clipboardController.autoSync ? Theme.success : Theme.textMuted
                    }
                    Text {
                        text: clipboardController.autoSync ? "Auto-sync ON" : "Auto-sync OFF"
                        color: clipboardController.autoSync ? Theme.success : Theme.textMuted
                        font.pixelSize: 12
                        font.weight: Font.DemiBold
                        font.family: Theme.bodyFont
                        anchors.verticalCenter: parent.verticalCenter
                    }
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: clipboardController.autoSync = !clipboardController.autoSync
                }
            }

            Button {
                text: "\u2191 Send PC Clipboard"
                anchors.verticalCenter: parent.verticalCenter
                enabled: towerServer.isBound
                onClicked: clipboardController.sendCurrentClipboard()
                background: Rectangle {
                    radius: 10
                    color: parent.enabled ? Theme.arcane : Theme.panel
                }
                contentItem: Text {
                    text: parent.text
                    color: parent.enabled ? "white" : Theme.textMuted
                    font.family: Theme.bodyFont
                    font.pixelSize: 12
                    font.weight: Font.DemiBold
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                    leftPadding: 14; rightPadding: 14
                }
            }
        }
    }

    // --- Status strip --------------------------------------------------
    Text {
        visible: clipboardController.statusMessage.length > 0
        width: root.width
        leftPadding: 16; rightPadding: 16; topPadding: 6; bottomPadding: 2
        text: clipboardController.statusMessage
        color: Theme.gold
        font.pixelSize: 12
        font.family: Theme.bodyFont
        elide: Text.ElideRight
    }

    // --- Composer ------------------------------------------------------
    Item {
        width: root.width
        height: 150

        Rectangle {
            anchors.fill: parent
            anchors.margins: 14
            radius: 14
            color: Theme.abyss
            border.width: 1
            border.color: composerInput.activeFocus ? Theme.arcaneBright : Theme.panelBorder

            Behavior on border.color { ColorAnimation { duration: 150 } }

            ScrollView {
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.top: parent.top
                anchors.bottom: composerBar.top
                anchors.margins: 10
                clip: true

                TextArea {
                    id: composerInput
                    placeholderText: "Type or paste text/links to beam to your phone\u2026 (Ctrl+Enter to send)"
                    placeholderTextColor: Theme.textMuted
                    color: Theme.textPrimary
                    font.family: "monospace"
                    font.pixelSize: 13
                    wrapMode: TextArea.Wrap
                    selectByMouse: true
                    background: Item {}
                    Keys.onReturnPressed: function(event) {
                        if (event.modifiers & Qt.ControlModifier) {
                            const txt = composerInput.text;
                            if (txt.length > 0 && towerServer.isBound) {
                                clipboardController.sendText(txt);
                                composerInput.clear();
                            }
                            event.accepted = true;
                        }
                    }
                }
            }

            Rectangle {
                id: composerBar
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.bottom: parent.bottom
                height: 44
                color: Qt.rgba(Theme.panel.r, Theme.panel.g, Theme.panel.b, 0.7)
                radius: 14

                Rectangle {
                    anchors.top: parent.top
                    width: parent.width
                    height: 1
                    color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.4)
                }

                Text {
                    anchors.left: parent.left
                    anchors.leftMargin: 14
                    anchors.verticalCenter: parent.verticalCenter
                    text: towerServer.isBound
                          ? "Synced PC \u2194 Phone over local Wi-Fi"
                          : "Bind a phone to beam clipboard text"
                    color: Theme.textMuted
                    font.pixelSize: 11
                    font.italic: true
                    font.family: Theme.bodyFont
                }

                Row {
                    anchors.right: parent.right
                    anchors.rightMargin: 10
                    anchors.verticalCenter: parent.verticalCenter
                    spacing: 8

                    Button {
                        text: "Clear"
                        visible: clipboardController.history.length > 0
                        onClicked: clipboardController.clearHistory()
                        background: Rectangle {
                            radius: 8
                            color: "transparent"
                            border.width: 1
                            border.color: Theme.panelBorder
                        }
                        contentItem: Text {
                            text: parent.text
                            color: Theme.textMuted
                            font.pixelSize: 12
                            leftPadding: 10; rightPadding: 10
                            horizontalAlignment: Text.AlignHCenter
                            verticalAlignment: Text.AlignVCenter
                        }
                    }

                    Button {
                        text: "Beam to Phone"
                        enabled: towerServer.isBound && composerInput.text.length > 0
                        onClicked: {
                            clipboardController.sendText(composerInput.text);
                            composerInput.clear();
                        }
                        background: Rectangle {
                            radius: 8
                            color: parent.enabled ? Theme.gold : Theme.panelAlt
                        }
                        contentItem: Text {
                            text: parent.text
                            color: parent.enabled ? Theme.voidColor : Theme.textMuted
                            font.pixelSize: 12
                            font.bold: true
                            leftPadding: 14; rightPadding: 14
                            horizontalAlignment: Text.AlignHCenter
                            verticalAlignment: Text.AlignVCenter
                        }
                    }
                }
            }
        }
    }

    // --- History list --------------------------------------------------
    Item {
        width: root.width
        height: root.height - 56 - 150 - (clipboardController.statusMessage.length > 0 ? 24 : 0)

        Column {
            anchors.centerIn: parent
            spacing: 10
            visible: clipboardController.history.length === 0

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: "\uD83D\uDCCB"
                font.pixelSize: 32
                color: Theme.textMuted
            }
            Text {
                text: "No clipboard scrolls beamed yet."
                font.italic: true
                font.family: Theme.bodyFont
                color: Theme.textMuted
            }
        }

        ListView {
            anchors.fill: parent
            anchors.leftMargin: 14
            anchors.rightMargin: 14
            anchors.bottomMargin: 14
            visible: clipboardController.history.length > 0
            model: clipboardController.history
            spacing: 8
            clip: true

            delegate: Rectangle {
                required property var modelData
                readonly property bool fromPhone: modelData.from === "phone"

                width: ListView.view.width
                height: entryCol.implicitHeight + 24
                radius: 12
                color: Theme.panel
                border.width: 1
                border.color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.55)

                Column {
                    id: entryCol
                    anchors.left: parent.left
                    anchors.right: actionRow.left
                    anchors.top: parent.top
                    anchors.margins: 12
                    spacing: 6

                    Row {
                        spacing: 8
                        Rectangle {
                            radius: 6
                            height: 20
                            width: badgeText.implicitWidth + 14
                            color: fromPhone
                                   ? Qt.rgba(Theme.arcane.r, Theme.arcane.g, Theme.arcane.b, 0.22)
                                   : Qt.rgba(Theme.gold.r, Theme.gold.g, Theme.gold.b, 0.16)
                            Text {
                                id: badgeText
                                anchors.centerIn: parent
                                text: fromPhone ? "Phone \u2192 PC" : "PC \u2192 Phone"
                                color: fromPhone ? Theme.arcaneBright : Theme.goldBright
                                font.pixelSize: 10
                                font.bold: true
                            }
                        }

                        Text {
                            text: modelData.time
                            color: Theme.textMuted
                            font.pixelSize: 11
                            font.family: "monospace"
                            anchors.verticalCenter: parent.verticalCenter
                        }
                    }

                    Text {
                        width: parent.width
                        text: modelData.text
                        color: Theme.textPrimary
                        font.family: "monospace"
                        font.pixelSize: 12
                        wrapMode: Text.WrapAnywhere
                        maximumLineCount: 4
                        elide: Text.ElideRight
                    }
                }

                Row {
                    id: actionRow
                    anchors.right: parent.right
                    anchors.rightMargin: 12
                    anchors.verticalCenter: parent.verticalCenter
                    spacing: 6

                    Button {
                        text: "Copy"
                        onClicked: clipboardController.copyToLocal(modelData.text)
                        background: Rectangle {
                            radius: 8
                            color: Theme.panelAlt
                            border.width: 1
                            border.color: Theme.panelBorder
                        }
                        contentItem: Text {
                            text: parent.text
                            color: Theme.textPrimary
                            font.pixelSize: 11
                            leftPadding: 10; rightPadding: 10
                            horizontalAlignment: Text.AlignHCenter
                            verticalAlignment: Text.AlignVCenter
                        }
                    }

                    Button {
                        text: "Send"
                        enabled: towerServer.isBound
                        onClicked: clipboardController.sendText(modelData.text)
                        background: Rectangle {
                            radius: 8
                            color: parent.enabled ? Theme.arcane : Theme.panelAlt
                        }
                        contentItem: Text {
                            text: parent.text
                            color: parent.enabled ? "white" : Theme.textMuted
                            font.pixelSize: 11
                            leftPadding: 10; rightPadding: 10
                            horizontalAlignment: Text.AlignHCenter
                            verticalAlignment: Text.AlignVCenter
                        }
                    }
                }
            }
        }
    }
}
