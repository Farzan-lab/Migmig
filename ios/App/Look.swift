import SwiftUI

enum Palette {
    static let paper = Color(hex: 0xFAFAF5)
    static let ink = Color(hex: 0x2B2A2E)
    static let lane = Color(hex: 0xF2AE2E)
    static let quiet = Color(hex: 0xE9E5DA)
    static let go = Color(hex: 0x2F9E68)
}

extension Color {
    init(hex: UInt32) {
        self.init(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255)
    }
}

/// The colors of one visit. Small text is a little darker where it needs to be.
struct Look {
    let letters: Color
    let lines: Color
    let text: Color

    static let all = [
        Look(letters: Color(hex: 0x5E3519), lines: Color(hex: 0xE79A1B), text: Color(hex: 0x5E3519)), // brown with honey
        Look(letters: Color(hex: 0xC8611A), lines: Color(hex: 0xC8611A), text: Color(hex: 0xAD4E0E)), // burnt orange
        Look(letters: Color(hex: 0x22405F), lines: Color(hex: 0x22405F), text: Color(hex: 0x22405F)), // dark blue
    ]

    /// Random, but never the same as last time.
    static func next() -> Look {
        let last = UserDefaults.standard.object(forKey: "look") as? Int
        let i = all.indices.filter { $0 != last }.randomElement() ?? 0
        UserDefaults.standard.set(i, forKey: "look")
        return all[i]
    }
}

/// The MigMig title. Its pulse races while connecting, beats once more when connected, and then rests.
struct TitleView: View {
    let look: Look
    let racing: Bool

    @State private var start = Date.distantPast
    @State private var resting = true

    private let beat = 0.72
    /// x, y and length of the wind lines, in the drawing's own units.
    private let wind: [(CGFloat, CGFloat, CGFloat)] = [(12, 18, 36), (4, 32, 44), (16, 45, 30)]

    var body: some View {
        TimelineView(.animation(paused: resting)) { timeline in
            let t = resting ? 0 : max(0, timeline.date.timeIntervalSince(start))
            ZStack {
                Image("title_line").renderingMode(.template).resizable().foregroundColor(look.lines)
                Image("title").renderingMode(.template).resizable().foregroundColor(look.letters)
                    .scaleEffect(1 + 0.055 * pulse(t), anchor: UnitPoint(x: 0.55, y: 0.62))
                Canvas { context, size in drawWind(&context, size, t) }
            }
            .frame(width: 251, height: 78)
        }
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement()
        .accessibilityLabel("MigMig")
        .accessibilityAddTraits(.isHeader)
        .task(id: racing) {
            if racing {
                start = Date()
                resting = false
            } else if !resting {
                start = Date()
                try? await Task.sleep(nanoseconds: UInt64(beat * 1e9))
                if !Task.isCancelled { resting = true }
            }
        }
    }

    /// Two knocks, the second one softer, like a heart.
    private func pulse(_ t: Double) -> Double {
        guard !resting, racing || t < beat else { return 0 }
        let p = t.truncatingRemainder(dividingBy: beat) / beat
        func knock(_ from: Double) -> Double {
            let x = (p - from) / 0.26
            return x <= 0 || x >= 1 ? 0 : sin(x * .pi)
        }
        return knock(0) + 0.55 * knock(0.28)
    }

    private func drawWind(_ context: inout GraphicsContext, _ size: CGSize, _ t: Double) {
        let k = size.width / 251
        for (i, w) in wind.enumerated() {
            let f = racing && !resting ? (t / 0.52 + Double(i) * 0.37).truncatingRemainder(dividingBy: 1) : -1
            let x = w.0 + (f < 0 ? 0 : CGFloat(12 - 24 * f))
            var line = Path()
            line.move(to: CGPoint(x: (x + w.2) * k, y: (w.1 - 1.75) * k))
            line.addLine(to: CGPoint(x: x * k, y: w.1 * k))
            line.addLine(to: CGPoint(x: (x + w.2) * k, y: (w.1 + 1.75) * k))
            line.closeSubpath()
            context.fill(line, with: .color(look.lines.opacity(f < 0 ? 1 : sin(f * .pi))))
        }
    }
}
