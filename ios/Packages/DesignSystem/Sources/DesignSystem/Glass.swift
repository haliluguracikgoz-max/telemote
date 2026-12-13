#if canImport(SwiftUI)
import SwiftUI

extension View {
    /// Liquid Glass behind this view on iOS 26 and later, in `shape`; a regular material with a
    /// hairline edge on iOS 18 to 25. `tint` colors the glass, or the material, as strongly as its
    /// own opacity: pass a translucent color for a light tint. `isInteractive` lets iOS 26 glass
    /// react to touches.
    public func glassSurface<S: Shape>(in shape: S, tint: Color? = nil, isInteractive: Bool = false) -> some View {
        modifier(GlassSurfaceModifier(shape: shape, tint: tint, isInteractive: isInteractive))
    }

    /// The screen background color, edge to edge (under the safe areas).
    public func screenBackground() -> some View {
        background {
            Tokens.Color.background.color.ignoresSafeArea()
        }
    }
}

/// Groups glass surfaces so they blend and morph together on iOS 26 (`GlassEffectContainer`).
/// On earlier systems it only shows its content.
public struct GlassGroup<Content: View>: View {
    private let spacing: CGFloat?
    private let content: Content

    public init(spacing: CGFloat? = nil, @ViewBuilder content: () -> Content) {
        self.spacing = spacing
        self.content = content()
    }

    public var body: some View {
        #if os(iOS)
        if #available(iOS 26.0, *) {
            if let spacing {
                GlassEffectContainer(spacing: spacing) {
                    content
                }
            } else {
                GlassEffectContainer {
                    content
                }
            }
        } else {
            content
        }
        #else
        content
        #endif
    }
}

private struct GlassSurfaceModifier<S: Shape>: ViewModifier {
    let shape: S
    let tint: Color?
    let isInteractive: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 26.0, *) {
            content.glassEffect(glass, in: shape)
        } else {
            materialFallback(content)
        }
        #else
        materialFallback(content)
        #endif
    }

    #if os(iOS)
    @available(iOS 26.0, *)
    private var glass: Glass {
        var glass = Glass.regular
        if let tint {
            glass = glass.tint(tint)
        }
        if isInteractive {
            glass = glass.interactive()
        }
        return glass
    }
    #endif

    private func materialFallback(_ content: Content) -> some View {
        content
            .background {
                ZStack {
                    shape.fill(.regularMaterial)
                    if let tint {
                        // iOS 26 glass shows a tint at about its own opacity (a 20 % tint measured
                        // 20 %, #13), so the material does too.
                        shape.fill(tint)
                    }
                }
            }
            .overlay {
                shape.stroke(Tokens.Color.separator.color.opacity(0.7), lineWidth: 0.5)
            }
    }
}
#endif
