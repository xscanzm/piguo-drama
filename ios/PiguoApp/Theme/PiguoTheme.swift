// SPDX-License-Identifier: GPL-3.0-only
import SwiftUI

enum PiguoTheme {
    static let coralRed = Color(red: 1.0, green: 0.231, blue: 0.361)       // #FF3B5C
    static let coralRedDark = Color(red: 0.878, green: 0.157, blue: 0.286) // #E02849
    static let goldAccent = Color(red: 1.0, green: 0.722, blue: 0.302)     // #FFB84D
    static let bgBlack = Color(red: 0.051, green: 0.051, blue: 0.059)      // #0D0D0F
    static let surfaceDark = Color(red: 0.094, green: 0.094, blue: 0.114)  // #18181D
    static let surfaceElevated = Color(red: 0.137, green: 0.137, blue: 0.169) // #23232B
    static let textPrimary = Color(red: 0.961, green: 0.961, blue: 0.969)  // #F5F5F7
    static let textSecondary = Color(red: 0.627, green: 0.639, blue: 0.694) // #A0A3B1

    static func gradeColor(_ grade: String, isPending: Bool = false) -> Color {
        if isPending { return Color(red: 0.45, green: 0.65, blue: 0.95) }
        switch grade.uppercased() {
        case "S": return Color(red: 1.0, green: 0.72, blue: 0.22)
        case "A": return Color(red: 0.24, green: 0.80, blue: 0.56)
        case "B": return Color(red: 0.42, green: 0.62, blue: 0.95)
        case "C": return Color(red: 0.58, green: 0.59, blue: 0.66)
        default: return textSecondary
        }
    }
}
