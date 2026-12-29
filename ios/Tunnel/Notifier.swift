import UserNotifications

/// Tells the user when the VPN connects or loses its connection. iOS itself shows the small VPN sign.
/// Only used on the main queue.
final class Notifier {
    private static let id = "state"
    private var told: Bool?
    private var pending: DispatchWorkItem?

    func change(connected: Bool, route: String) {
        pending?.cancel()
        pending = nil
        if connected {
            guard told != true else { return }
            told = true
            show("وصل هستید", "مسیر \(route)")
        } else if told == true {
            // A short gap, such as Wi-Fi to mobile data, is not worth a message.
            let work = DispatchWorkItem { [weak self] in
                self?.told = false
                self?.show("اتصال قطع شد", "خودکار دوباره تلاش می‌کنیم.")
            }
            pending = work
            DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: work)
        }
    }

    func clear() {
        pending?.cancel()
        told = nil
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [Notifier.id])
    }

    /// The same id every time, so a new message replaces the old one. No sound.
    private func show(_ title: String, _ body: String) {
        let c = UNMutableNotificationContent()
        c.title = title
        c.body = body
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: Notifier.id, content: c, trigger: nil))
    }
}
