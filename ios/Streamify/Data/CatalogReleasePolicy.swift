import Foundation

enum CatalogReleaseScope: Equatable, Sendable { case released, upcoming, all }

/// Catalog dates describe a title's first release, never its next episode.
/// Search and direct details intentionally retain unreleased titles.
enum CatalogReleasePolicy {
    static func dateKey(_ date: Date, calendar: Calendar = Calendar(identifier: .gregorian)) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    static func validDate(_ value: String, calendar: Calendar = Calendar(identifier: .gregorian)) -> String? {
        let value = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.count == 10 else { return nil }
        let parts = value.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              parts.allSatisfy({ $0.allSatisfy({ $0.isASCII && $0.isNumber }) }),
              let year = Int(parts[0]), year > 0, let month = Int(parts[1]), let day = Int(parts[2]),
              let date = calendar.date(from: DateComponents(year: year, month: month, day: day)),
              dateKey(date, calendar: calendar) == value else { return nil }
        return value
    }

    static func isReleased(_ media: MediaItem, now: Date = Date(), calendar: Calendar = Calendar(identifier: .gregorian)) -> Bool {
        if media.kind == .anime, media.catalogReleaseStatus == "NOT_YET_RELEASED" { return false }
        if let date = validDate(media.releaseDate, calendar: calendar) {
            return date <= dateKey(now, calendar: calendar)
        }
        // AniList can omit part of a fuzzy start date. A positive aired status
        // is stronger evidence than inventing January 1 for that title.
        if media.kind == .anime {
            if let status = media.catalogReleaseStatus,
               ["FINISHED", "RELEASING", "HIATUS"].contains(status) { return true }
            if media.releaseDate.count == 4, let year = Int(media.releaseDate), year > 0,
               year < calendar.component(.year, from: now) { return true }
        }
        return false
    }

    static func canContinueWatching(_ entry: WatchEntry, now: Date = Date(), calendar: Calendar = Calendar(identifier: .gregorian)) -> Bool {
        guard !entry.completed else { return false }
        if isReleased(entry.media, now: now, calendar: calendar) { return true }
        // Synced history can contain a later episode without a catalog premiere date.
        return entry.media.kind == .tv && (entry.season > 1 || entry.episode > 1)
            && validDate(entry.media.releaseDate, calendar: calendar) == nil
    }

    static func includes(_ media: MediaItem, scope: CatalogReleaseScope, now: Date = Date()) -> Bool {
        switch scope {
        case .released: return isReleased(media, now: now)
        case .upcoming: return !isReleased(media, now: now)
        case .all: return true
        }
    }

    static func parameters(kind: MediaKind, scope: CatalogReleaseScope, now: Date = Date()) -> [String: String] {
        guard kind != .anime, scope != .all else { return [:] }
        let key = kind == .movie ? "primary_release_date" : "first_air_date"
        if scope == .released { return ["\(key).lte": dateKey(now)] }
        let tomorrow = Calendar(identifier: .gregorian).date(byAdding: .day, value: 1, to: now) ?? now
        return ["\(key).gte": dateKey(tomorrow), "sort_by": "popularity.desc"]
    }

    static func label(_ media: MediaItem) -> String {
        guard let date = validDate(media.releaseDate) else { return "Release date TBA" }
        return "Releases \(date)"
    }

    /// Details can open from search or old history that lacks a premiere date.
    /// A missing date alone should not prevent those titles from playing.
    static func upcomingLabel(_ media: MediaItem, fallback: MediaItem? = nil, now: Date = Date(),
                              calendar: Calendar = Calendar(identifier: .gregorian)) -> String? {
        let date = validDate(media.releaseDate, calendar: calendar)
            ?? fallback.flatMap { validDate($0.releaseDate, calendar: calendar) }
        if let date, let label = upcomingDateLabel(date, now: now, calendar: calendar) { return label }
        let status = media.catalogReleaseStatus ?? fallback?.catalogReleaseStatus
        return media.kind == .anime && status == "NOT_YET_RELEASED" ? "Release date TBA" : nil
    }

    static func upcomingDateLabel(_ value: String, now: Date = Date(),
                                  calendar: Calendar = Calendar(identifier: .gregorian)) -> String? {
        guard let value = validDate(value, calendar: calendar), value > dateKey(now, calendar: calendar) else { return nil }
        let parts = value.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3,
              let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])) else { return nil }
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.dateStyle = .medium
        return "Releases \(formatter.string(from: date))"
    }
}
