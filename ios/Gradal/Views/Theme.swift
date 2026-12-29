import SwiftUI
import UIKit

extension Color {
    init(light: UInt32, dark: UInt32) {
        self.init(UIColor { traits in
            let v = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255,
                           blue: CGFloat(v & 255) / 255, alpha: 1)
        })
    }
}

/// The app's colours, light and dark.
enum Theme {
    static let page = Color(light: 0xF3F5F4, dark: 0x0C1210)
    static let card = Color(light: 0xFFFFFF, dark: 0x17201D)
    static let line = Color(light: 0xE2E8E5, dark: 0x26322D)
    static let fill = Color(light: 0xE4EAE7, dark: 0x202B27)
    static let muted = Color(light: 0x5F6C66, dark: 0x9AA8A2)
    static let green = Color(light: 0x14875F, dark: 0x1F9A6E)       // fills
    static let greenInk = Color(light: 0x0D6446, dark: 0x7FDCB8)    // text
    static let greenSoft = Color(light: 0xE0F2EA, dark: 0x143528)
    static let red = Color(light: 0xC8372D, dark: 0xFF8A80)
    static let redSoft = Color(light: 0xFBE6E4, dark: 0x3D1C1A)
    static let amber = Color(light: 0x9A6206, dark: 0xF2C063)
    static let amberSoft = Color(light: 0xFBEED5, dark: 0x3A2B10)
}

/// A mark read left to right inside Arabic text: 18 / 20.
func markText(_ earned: Double, _ possible: Double) -> String {
    "\u{2066}\(fmt(earned)) / \(fmt(possible))\u{2069}"
}

/// A scrolling page of cards.
struct CardPage<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 10) { content }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 24)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Theme.page.ignoresSafeArea())
    }
}

struct Card<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 0) { content }
            .frame(maxWidth: .infinity)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 16))
    }
}

struct CardLine: View {
    var body: some View { Theme.line.frame(height: 1) }
}

struct CardTitle: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text).font(.headline).padding(.top, 10).padding(.horizontal, 2).accessibilityAddTraits(.isHeader)
    }
}

/// A title, a smaller line under it, and something at the end of the row.
struct CardRow<End: View>: View {
    let title: String
    var note = ""
    var lead = ""
    var tint: Color = .primary
    @ViewBuilder let end: End

    var body: some View {
        HStack(spacing: 10) {
            if !lead.isEmpty {
                Text(lead).font(.callout.monospacedDigit()).foregroundColor(Theme.muted)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).foregroundColor(tint)
                if !note.isEmpty { Text(note).font(.footnote).foregroundColor(Theme.muted) }
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 6)
            end
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 50)
        .contentShape(Rectangle())
    }
}

struct Forward: View {
    var body: some View {
        Image(systemName: "chevron.forward").font(.footnote.bold()).foregroundColor(Theme.muted)
    }
}

struct Pill: View {
    enum Kind { case good, wait, bad }
    let text: String
    var kind = Kind.good

    var body: some View {
        Text(text)
            .font(.footnote)
            .lineLimit(1)
            .padding(.horizontal, 9)
            .padding(.vertical, 3)
            .background(kind == .good ? Theme.greenSoft : kind == .wait ? Theme.amberSoft : Theme.redSoft,
                        in: RoundedRectangle(cornerRadius: 9))
            .foregroundColor(kind == .good ? Theme.greenInk : kind == .wait ? Theme.amber : Theme.red)
    }
}

struct Bar: View {
    let share: Double                // 0…1
    var color = Theme.green

    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.fill)
                Capsule().fill(color).frame(width: g.size.width * min(max(share, 0), 1))
            }
        }
        .frame(height: 6)
        .accessibilityHidden(true)
    }
}

/// One choice out of a few, as chips that scroll when they do not fit.
struct Chips<Value: Hashable>: View {
    let options: [(Value, String)]
    @Binding var selected: Value

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(options.indices, id: \.self) { i in
                    Chip(title: options[i].1, on: selected == options[i].0) { selected = options[i].0 }
                }
            }
        }
    }
}

struct Chip: View {
    let title: String
    let on: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline)
                .padding(.horizontal, 14)
                .frame(minHeight: 40)
                .background(on ? Theme.green : Theme.card, in: RoundedRectangle(cornerRadius: 12))
                .foregroundColor(on ? .white : .primary)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

struct BigButtonStyle: ButtonStyle {
    var quiet = false
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(quiet ? .callout.weight(.medium) : .headline)
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .frame(maxWidth: .infinity, minHeight: quiet ? 48 : 52)
            .padding(.horizontal, 10)
            .background(quiet ? Theme.fill : Theme.green, in: RoundedRectangle(cornerRadius: 15))
            .foregroundColor(quiet ? .primary : .white)
            .opacity(!enabled ? 0.45 : configuration.isPressed ? 0.75 : 1)
    }
}

/// The main action, always in reach above the tabs.
struct BottomBar<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 8) { content }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Theme.page)
            .overlay(alignment: .top) { CardLine() }
    }
}

/// A big choice: a picture, a title and one line about it.
struct WayRow: View {
    let icon: String
    let title: String
    let note: String
    var on = false

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .font(.title3)
                .frame(width: 48, height: 48)
                .background(Theme.greenSoft, in: RoundedRectangle(cornerRadius: 13))
                .foregroundColor(Theme.greenInk)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(.semibold)).foregroundColor(.primary)
                Text(note).font(.footnote).foregroundColor(Theme.muted)
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(on ? Theme.green : .clear, lineWidth: 2))
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// A text field on a card.
/// A field that may hold a formula alone: written and read from the left, kept at the right edge.
struct FormulaField: ViewModifier {
    let text: String

    func body(content: Content) -> some View {
        content
            .multilineTextAlignment(Formula.alone(text) ? .trailing : .leading)
            .environment(\.layoutDirection, Formula.alone(text) ? .leftToRight : .rightToLeft)
    }
}

struct CardField: ViewModifier {
    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 14)
            .frame(minHeight: 48)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 13))
    }
}

/// Class chips to tick for a test.
struct ClassChips: View {
    @EnvironmentObject private var store: Store
    @Binding var selected: [String]

    var body: some View {
        if store.activeClasses.isEmpty {
            Text("لا فصول بعد: أضفها من تبويب «الطلاب».").font(.callout).foregroundColor(Theme.muted)
        } else {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 8)], alignment: .leading, spacing: 8) {
                ForEach(store.activeClasses) { cls in
                    let on = selected.contains(cls.id)
                    Button {
                        if on { selected.removeAll { $0 == cls.id } } else { selected.append(cls.id) }
                    } label: {
                        Text(cls.name)
                            .font(.subheadline)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                            .frame(maxWidth: .infinity, minHeight: 42)
                            .padding(.horizontal, 8)
                            .background(on ? Theme.green : Theme.card, in: RoundedRectangle(cornerRadius: 12))
                            .foregroundColor(on ? .white : .primary)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
        }
    }
}

extension View {
    /// The app's own page colour behind a system list or form.
    func themedPage() -> some View {
        scrollContentBackground(.hidden).background(Theme.page.ignoresSafeArea())
    }
}
