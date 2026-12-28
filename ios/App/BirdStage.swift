import SwiftUI
import UIKit

/// The bird's stage. Empty until the user taps "connect". Then the bird comes running from far away and
/// keeps running until the VPN is really connected. Only then the green circle closes around it.
struct BirdStage: View {
    enum Mode { case empty, run, wait, on }

    let mode: Mode
    @State private var film = Film()
    @State private var resting = true

    var body: some View {
        TimelineView(.animation(paused: resting)) { timeline in
            Canvas { context, size in
                film.draw(&context, size, mode: mode, now: timeline.date)
            }
        }
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityHidden(true)
        .task(id: mode) {
            resting = false
            // At rest nothing is redrawn, which saves battery.
            let seconds: Double
            switch mode {
            case .run: return
            case .on: seconds = 4
            case .empty, .wait: seconds = 0.6
            }
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1e9))
            if !Task.isCancelled { resting = true }
        }
    }
}

private final class Film {
    private static let pictures: [Int: Image] = {
        var all: [Int: Image] = [:]
        for n in 4...29 {
            if let path = Bundle.main.path(forResource: String(format: "bird_%02d", n), ofType: "webp"),
               let picture = UIImage(contentsOfFile: path) {
                all[n] = Image(uiImage: picture)
            }
        }
        return all
    }()

    private let step = 0.1 // the animation was drawn at 10 pictures a second
    private let feet: CGFloat = 0.87 // where the ground is in every picture
    private var mode: BirdStage.Mode?
    private var way = 0.0 // 0: at the horizon, 1: in front of the user
    private var alpha = 0.0
    private var running = 0.0
    private var stopped = 0.0
    private var picture = 4
    private var last: Date?

    private func change(to next: BirdStage.Mode) {
        let first = mode == nil
        if next == .run, first || mode == .empty { way = 0 }
        if next != .on { stopped = 0 }
        // Opened while already connected: show the last picture, not the whole story again.
        if first, next == .on { stopped = 60 }
        if (first && next != .run) || next == .wait { way = 1 }
        if next != .empty { alpha = 1 }
        mode = next
        last = nil
    }

    func draw(_ context: inout GraphicsContext, _ size: CGSize, mode next: BirdStage.Mode, now: Date) {
        if mode != next { change(to: next) }
        let dt = last.map { min(0.12, max(0, now.timeIntervalSince($0))) } ?? 0
        last = now

        switch next {
        case .run, .on:
            // A fast connection is never held back: the bird simply sprints the rest of the way.
            way = min(1, way + dt / (next == .on ? 0.65 : 2))
            running += dt
            if next == .on, way >= 1 {
                stopped += dt
                picture = min(29, 12 + Int(stopped / step))
            } else {
                picture = 4 + Int(running / step) % 8
            }
        case .wait:
            picture = 13
        case .empty:
            alpha -= dt / 0.22
            if alpha <= 0 { return }
        }
        guard let image = Film.pictures[picture] else { return }

        // Simple perspective: size and distance from the vanishing point grow together.
        let s = CGFloat(1 / (1 + 11 * pow(1 - way, 1.35)))
        let h = size.height
        let far = CGPoint(x: size.width * 0.10, y: h * 0.42)
        let x = far.x + (size.width / 2 - far.x) * s
        let ground = far.y + (h * feet - far.y) * s
        var bird = context
        bird.opacity = min(1, alpha)
        bird.draw(image, in: CGRect(x: x - h / 2 * s, y: ground - h * feet * s, width: h * s, height: h * s))

        guard next == .on, way >= 1 else { return }
        let sweep = min(1, max(0, (stopped - 0.35) / 0.6))
        guard sweep > 0 else { return }
        let part = 1 - pow(1 - sweep, 3)
        let circle = Path {
            $0.addArc(center: CGPoint(x: size.width / 2, y: h / 2), radius: h / 2 - 4,
                      startAngle: .degrees(-90), endAngle: .degrees(-90 + 360 * part), clockwise: false)
        }
        context.stroke(circle, with: .color(Palette.go), style: StrokeStyle(lineWidth: 6, lineCap: .round))
    }
}
