// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

struct DramaPosterCard: View {
    let drama: DramaSummary
    var badgeText: String? = nil
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            VStack(alignment: .leading, spacing: 6) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12)
                        .fill(PiguoTheme.surfaceElevated)
                    AsyncImage(url: URL(string: drama.cover)) { phase in
                        switch phase {
                        case .success(let image):
                            image
                                .resizable()
                                .aspectRatio(contentMode: .fill)
                        case .failure:
                            Image(systemName: "film")
                                .font(.title2)
                                .foregroundStyle(PiguoTheme.textSecondary.opacity(0.6))
                        default:
                            Color.clear
                        }
                    }
                    .aspectRatio(3 / 4, contentMode: .fit)
                    .clipped()
                }
                .aspectRatio(3 / 4, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .overlay(alignment: .topLeading) {
                    if let rank = drama.rank {
                        Text("\(rank)")
                            .font(.system(size: 12, weight: .bold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(rank <= 3 ? PiguoTheme.coralRed : Color.black.opacity(0.68), in: RoundedRectangle(cornerRadius: 6))
                            .padding(6)
                    } else if let badgeText, !badgeText.isEmpty {
                        Text(badgeText)
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(PiguoTheme.coralRed.opacity(0.9), in: Capsule())
                            .padding(6)
                    } else if drama.isNewTag {
                        Text("新剧")
                            .font(.system(size: 10, weight: .bold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(PiguoTheme.coralRed, in: Capsule())
                            .padding(6)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if let q = drama.quality {
                        QualityCompactBadge(report: q)
                            .padding(6)
                    } else if let rating = drama.officialRating {
                        Text(String(format: "%.1f分", rating))
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(PiguoTheme.goldAccent)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(Color.black.opacity(0.75), in: Capsule())
                            .padding(6)
                    }
                }

                Text(drama.title)
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(PiguoTheme.textPrimary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)

                HStack(spacing: 4) {
                    ForEach(drama.displayTags.prefix(2), id: \.self) { tag in
                        Text(tag)
                            .font(.system(size: 10, weight: .medium))
                            .foregroundStyle(PiguoTheme.textSecondary)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(PiguoTheme.surfaceElevated, in: RoundedRectangle(cornerRadius: 4))
                            .lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    if drama.episodeCount > 0 {
                        Text("\(drama.episodeCount)集")
                            .font(.system(size: 11))
                            .foregroundStyle(PiguoTheme.textSecondary)
                    }
                }
            }
        }
        .buttonStyle(.plain)
    }
}
