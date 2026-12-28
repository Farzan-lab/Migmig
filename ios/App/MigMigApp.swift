import SwiftUI

@main
struct MigMigApp: App {
    @StateObject private var vpn = VPN()

    var body: some Scene {
        WindowGroup {
            HomeView()
                .environmentObject(vpn)
                .environment(\.layoutDirection, .rightToLeft)
                .environment(\.locale, Locale(identifier: "fa"))
                .preferredColorScheme(.light)
        }
    }
}

struct HomeView: View {
    @EnvironmentObject private var vpn: VPN
    @Environment(\.scenePhase) private var scene
    @State private var look = Look.next()
    @State private var wasAway = false
    @State private var enteringCode = false
    @State private var choosingRoute = false
    @State private var explainingAlways = false

    private var busy: Bool { vpn.phase == .connecting || vpn.phase == .retrying }

    var body: some View {
        GeometryReader { page in
            VStack(spacing: 0) {
                TitleView(look: look, racing: busy)
                Spacer(minLength: 8)
                BirdStage(mode: stage)
                    .frame(height: min(page.size.width * 0.62, page.size.height * 0.35, 270))
                Text(status).font(.system(size: 21, weight: .bold)).padding(.top, 16)
                Text(detail).font(.system(size: 16)).multilineTextAlignment(.center)
                    .frame(minHeight: 48, alignment: .top).padding(.top, 6)
                mainButton.padding(.top, 10)
                Spacer(minLength: 8)
                if vpn.hasCode { footer }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 20)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .foregroundColor(look.text)
        .background(Palette.paper.ignoresSafeArea())
        .task { await vpn.load() }
        .onChange(of: scene) { now in
            if now == .background { wasAway = true }
            if now == .active, wasAway {
                wasAway = false
                look = Look.next() // new colors on every visit
            }
            vpn.setVisible(now == .active)
        }
        .onChange(of: vpn.phase) { now in
            if now == .connected { UINotificationFeedbackGenerator().notificationOccurred(.success) }
        }
        .sheet(isPresented: $enteringCode) { CodeView() }
        .confirmationDialog("انتخاب مسیر", isPresented: $choosingRoute, titleVisibility: .visible) {
            Button(vpn.pinned == nil ? "✓ خودکار (پیشنهادی)" : "خودکار (پیشنهادی)") { Task { await vpn.pin(nil) } }
            ForEach(vpn.routes) { r in
                Button(vpn.pinned == r.id ? "✓ \(r.name)" : r.name) { Task { await vpn.pin(r.id) } }
            }
            Button("انصراف", role: .cancel) {}
        }
        .alert(vpn.always ? "«همیشه وصل» خاموش شود؟" : "«همیشه وصل» روشن شود؟", isPresented: $explainingAlways) {
            Button(vpn.always ? "خاموش کن" : "روشن کن") { Task { await vpn.setAlways(!vpn.always) } }
            Button("انصراف", role: .cancel) {}
        } message: {
            Text("وقتی روشن باشد، گوشی خودش وصل می‌شود، حتی بعد از خاموش و روشن شدن. با زدن «قطع کن» خاموش می‌شود.")
        }
        .alert("میگ‌میگ", isPresented: Binding(get: { vpn.message != nil }, set: { if !$0 { vpn.message = nil } })) {
            Button("باشه", role: .cancel) {}
        } message: {
            Text(vpn.message ?? "")
        }
    }

    private var stage: BirdStage.Mode {
        switch vpn.phase {
        case .off: return .empty
        case .connected: return .on
        case .noNetwork: return .wait
        case .connecting, .retrying: return .run
        }
    }

    private var status: String {
        switch vpn.phase {
        case .off: return vpn.hasCode ? "وصل نیستید" : "خوش آمدید"
        case .connecting: return "در حال اتصال…"
        case .connected: return "وصل هستید"
        case .retrying: return "در جست‌وجوی مسیر دیگر…"
        case .noNetwork: return "گوشی اینترنت ندارد"
        }
    }

    private var detail: String {
        switch vpn.phase {
        case .off: return vpn.hasCode ? "برای اتصال، دکمه را بزنید." : "کد دعوت را کپی کنید و دکمه را بزنید."
        case .connecting: return ""
        case .connected: return "\(vpn.route)، \(vpn.ping.formatted(.number.grouping(.never).locale(Locale(identifier: "fa")))) میلی‌ثانیه"
        case .retrying: return "اینترنت ضعیف است یا مسیرها بسته‌اند. خودکار دوباره تلاش می‌کنیم."
        case .noNetwork: return "با روشن شدن وای‌فای یا دیتا، خودکار وصل می‌شود."
        }
    }

    private var mainButton: some View {
        Button {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            if !vpn.hasCode {
                enteringCode = true
            } else if vpn.phase == .off {
                Task { await vpn.connect() }
            } else {
                Task { await vpn.disconnect() }
            }
        } label: {
            Text(!vpn.hasCode ? "وارد کردن کد" : vpn.phase == .off ? "وصل شو" : "قطع کن")
                .font(.system(size: 19, weight: .bold))
                .foregroundColor(Palette.ink)
                .frame(minWidth: 168, minHeight: 52)
                .padding(.horizontal, 12)
                .background(Capsule().fill(vpn.phase == .off ? Palette.lane : Palette.quiet))
        }
        .buttonStyle(.plain)
    }

    private var footer: some View {
        HStack(spacing: 4) {
            footerButton("انتخاب مسیر") { choosingRoute = true }
            footerButton(vpn.always ? "همیشه وصل ✓" : "همیشه وصل") { explainingAlways = true }
            footerButton("کد دعوت") { enteringCode = true }
        }
    }

    private func footerButton(_ title: String, _ action: @escaping () -> Void) -> some View {
        Button(title, action: action)
            .font(.system(size: 16))
            .buttonStyle(.plain)
            .padding(.horizontal, 10)
            .frame(minHeight: 44)
    }
}

/// Entering an invite code. The paste button needs no extra permission question from iOS.
struct CodeView: View {
    @EnvironmentObject private var vpn: VPN
    @Environment(\.dismiss) private var dismiss
    @State private var code = ""

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 16) {
                PasteButton(payloadType: String.self) { texts in
                    let text = texts.first ?? ""
                    Task { @MainActor in code = text }
                }
                .buttonBorderShape(.capsule)
                TextEditor(text: $code)
                    .font(.system(size: 14, design: .monospaced))
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .environment(\.layoutDirection, .leftToRight)
                    .frame(height: 150)
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Palette.quiet, lineWidth: 2))
                Text("اینترنت شما از سرور صاحب این کد رد می‌شود. فقط کد کسی را ذخیره کنید که به او اعتماد دارید.")
                    .font(.system(size: 15))
                Button {
                    let text = code
                    dismiss()
                    Task { await vpn.use(code: text) }
                } label: {
                    Text("ذخیره و اتصال").font(.system(size: 18, weight: .bold)).foregroundColor(Palette.ink)
                        .frame(maxWidth: .infinity, minHeight: 52)
                        .background(Capsule().fill(Palette.lane))
                }
                .buttonStyle(.plain)
                .disabled(!code.contains("migmig1."))
                .opacity(code.contains("migmig1.") ? 1 : 0.45)
                Spacer()
            }
            .padding(20)
            .background(Palette.paper.ignoresSafeArea())
            .navigationTitle("کد دعوت")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("انصراف") { dismiss() } } }
        }
        .environment(\.layoutDirection, .rightToLeft)
    }
}
