import SwiftUI

/// 公交查询（城市/线路/站点检索、GPS 附近站牌、实时车辆动态与线路收藏）。
struct BusView: View {
    @EnvironmentObject private var app: AppModel
    @State private var cities: [BusCity] = []
    @State private var selectedCity: BusCity?
    @State private var showCityPicker = false

    @State private var allLines: [BusLine] = []
    @State private var showAllLines = false

    @State private var query = ""
    @State private var searchResult = BusSearchResult()
    @State private var searching = false
    @State private var searchTask: Task<Void, Never>?

    @State private var nearbyGroups: [BusNeighbourhood] = []
    @State private var expandedNearbyIds: Set<String> = []
    @State private var currentPoint: GeoPoint?
    @State private var locationLabel = "校园附近"
    @State private var locating = false
    @State private var loading = false
    @State private var error: String?

    @State private var favorites: [BusFavoriteLine] = []
    @State private var activeStation: BusStation?
    @State private var activeLine: BusLine?

    private let cityIdKey = "japt.bus.cityId"
    private let favFile = "bus_favorites.json"

    private var filteredLines: [BusLine] {
        let q = query.trimmed
        guard !q.isEmpty else { return allLines }
        var seen = Set<String>()
        var out: [BusLine] = []
        for l in searchResult.lines + allLines {
            if l.name.localizedCaseInsensitiveContains(q) || l.start.localizedCaseInsensitiveContains(q) || l.end.localizedCaseInsensitiveContains(q) {
                if seen.insert(l.identity).inserted { out.append(l) }
            }
        }
        return out
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    topBar
                    searchBar
                    if let err = error { errorCard(err) }
                    if !query.trimmed.isEmpty {
                        searchResultsSection
                    } else {
                        if !favorites.isEmpty { favoritesSection }
                        nearbySection
                        allLinesSection
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 32)
            }
            .refreshable {
                if let city = selectedCity {
                    await reloadCity(city, point: currentPoint)
                } else {
                    await bootstrap()
                }
            }
        }
        .navigationTitle("公交查询")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showCityPicker = true
                } label: {
                    HStack(spacing: 4) {
                        Text(selectedCity?.name ?? "选城市").font(.subheadline.weight(.semibold))
                        Image(systemName: "chevron.down").font(.caption2)
                    }
                }
            }
        }
        .sheet(isPresented: $showCityPicker) {
            BusCityPickerSheet(cities: cities, selectedId: selectedCity?.id) { city in
                showCityPicker = false
                selectCity(city)
            }
            .environmentObject(app)
        }
        .sheet(item: $activeStation) { station in
            if let city = selectedCity {
                BusStationBoardSheet(city: city, station: station) { line in
                    activeStation = nil
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) {
                        activeLine = line
                    }
                }
                .environmentObject(app)
            }
        }
        .sheet(item: $activeLine) { line in
            if let city = selectedCity {
                BusLineDetailSheet(
                    city: city,
                    line: line,
                    point: currentPoint,
                    isFavorite: isFavorite(line, cityId: city.id),
                    onToggleFavorite: { toggleFavorite(line, city: city) }
                )
                .environmentObject(app)
            }
        }
        .task {
            favorites = DiskStore.load([BusFavoriteLine].self, name: favFile) ?? []
            if cities.isEmpty { await bootstrap() }
        }
    }

    // MARK: - Top Bar & Search

    private var topBar: some View {
        GlassCard(padding: 14, cornerRadius: 22) {
            HStack(spacing: 10) {
                IconBadge(icon: "bus.fill", color: app.accentColor, size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(selectedCity?.name ?? "吉安") · \(locationLabel)")
                        .font(.subheadline.weight(.bold))
                    if !allLines.isEmpty {
                        Text("\(allLines.count) 条线路")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 4)
                Button {
                    Task { await locateUser() }
                } label: {
                    HStack(spacing: 4) {
                        if locating {
                            ProgressView().controlSize(.mini)
                        } else {
                            Image(systemName: "location.fill")
                        }
                        Text("定位")
                    }
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 12).padding(.vertical, 7)
                    .background(Capsule().fill(app.accentColor))
                }
                .buttonStyle(.plain)
                .disabled(locating)
            }
        }
    }

    private var searchBar: some View {
        GlassCard(padding: 10, cornerRadius: 18) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("搜索线路（如 1路 / 高铁）或站点名", text: $query)
                    .font(.subheadline)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .onChange(of: query) { _, val in scheduleSearch(val) }
                if searching { ProgressView().controlSize(.small) }
                if !query.isEmpty {
                    Button {
                        query = ""
                        searchResult = BusSearchResult()
                    } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func errorCard(_ msg: String) -> some View {
        GlassCard(padding: 12, cornerRadius: 16) {
            HStack(spacing: 8) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                Text(msg).font(.caption).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    // MARK: - Search Results

    private var searchResultsSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !searchResult.stations.isEmpty {
                SectionHeader(title: "匹配站点", trailing: "\(searchResult.stations.count) 个")
                GlassCard(padding: 4, cornerRadius: 22) {
                    VStack(spacing: 0) {
                        ForEach(Array(searchResult.stations.prefix(15).enumerated()), id: \.element.id) { idx, st in
                            Button { activeStation = st } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: "mappin.circle.fill").foregroundStyle(app.accentColor)
                                    Text(st.name).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                                    Spacer()
                                    Image(systemName: "chevron.right").font(.caption2).foregroundStyle(.tertiary)
                                }
                                .padding(.horizontal, 12).padding(.vertical, 11)
                            }
                            .buttonStyle(.plain)
                            if idx < min(searchResult.stations.count, 15) - 1 { Divider().padding(.leading, 36) }
                        }
                    }
                }
            }

            SectionHeader(title: "匹配线路", trailing: "\(filteredLines.count) 条")
            if filteredLines.isEmpty {
                GlassCard(padding: 18) {
                    Text(searching ? "正在检索…" : "没有找到匹配的线路或站点")
                        .font(.caption).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                }
            } else {
                GlassCard(padding: 4, cornerRadius: 22) {
                    VStack(spacing: 0) {
                        ForEach(Array(filteredLines.prefix(30).enumerated()), id: \.element.identity) { idx, line in
                            lineRow(line)
                            if idx < min(filteredLines.count, 30) - 1 { Divider().padding(.leading, 14) }
                        }
                    }
                }
            }
        }
    }

    // MARK: - Favorites

    private var favoritesSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeader(title: "收藏线路", trailing: "\(favorites.count) 条")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach(favorites) { fav in
                        Button {
                            if selectedCity?.id != fav.cityId, let c = cities.first(where: { $0.id == fav.cityId }) {
                                selectedCity = c
                            }
                            activeLine = fav.line
                        } label: {
                            GlassCard(padding: 12, cornerRadius: 18) {
                                VStack(alignment: .leading, spacing: 4) {
                                    HStack(spacing: 6) {
                                        Text(fav.line.name).font(.subheadline.weight(.bold)).foregroundStyle(app.accentColor)
                                        Text(fav.cityName).font(.caption2).foregroundStyle(.secondary)
                                    }
                                    Text(BusPresentation.directionLabel(fav.line))
                                        .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                                }
                                .frame(minWidth: 110, alignment: .leading)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    // MARK: - Nearby

    private var nearbySection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "附近站牌", trailing: nearbyGroups.isEmpty ? nil : "\(nearbyGroups.count) 站")
            if loading && nearbyGroups.isEmpty {
                GlassCard(padding: 20) {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("正在获取附近公交站牌…").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else if nearbyGroups.isEmpty {
                GlassCard(padding: 16) {
                    HStack(spacing: 10) {
                        Image(systemName: "location.slash").foregroundStyle(.secondary)
                        Text(currentPoint == nil ? "定位后查看附近站牌" : "附近暂无站牌")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            } else {
                ForEach(nearbyGroups.prefix(10)) { group in
                    nearbyCard(group)
                }
            }
        }
    }

    private func nearbyCard(_ group: BusNeighbourhood) -> some View {
        let expanded = expandedNearbyIds.contains(group.id)
        let shown = expanded ? group.lines : Array(group.lines.prefix(4))
        let distText = BusPresentation.distanceLabel(group.station.distanceMeters)
        return GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "mappin.and.ellipse").foregroundStyle(app.accentColor)
                    Text(group.station.name).font(.subheadline.weight(.bold)).lineLimit(1)
                    if !distText.isEmpty {
                        Text(distText).font(.caption2.weight(.semibold)).foregroundStyle(.secondary)
                            .padding(.horizontal, 7).padding(.vertical, 3)
                            .background(Capsule().fill(Color.primary.opacity(0.06)))
                    }
                    Spacer()
                    Button("站牌") { activeStation = group.station }
                        .font(.caption.weight(.bold))
                        .foregroundStyle(app.accentColor)
                        .buttonStyle(.plain)
                }

                ForEach(shown) { board in
                    Button { activeLine = board.line } label: {
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(board.line.name).font(.subheadline.weight(.bold)).foregroundStyle(.primary)
                                Text(BusPresentation.directionLabel(board.line))
                                    .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                            Spacer(minLength: 6)
                            if let first = board.arrivals.first {
                                Text(BusPresentation.arrivalLabel(first))
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(first.etaMinutes == 0 || first.stopsAway == 0 ? Color(hex: 0x16A34A) : app.accentColor)
                            } else {
                                Text(BusPresentation.statusLabel(board.line, hasArrivals: false))
                                    .font(.caption2).foregroundStyle(.tertiary)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                    .buttonStyle(.plain)
                }

                if group.lines.count > 4 {
                    Button {
                        if expanded { expandedNearbyIds.remove(group.id) } else { expandedNearbyIds.insert(group.id) }
                    } label: {
                        Text(expanded ? "收起部分线路" : "展开其余 \(group.lines.count - 4) 条线路")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(app.accentColor)
                            .frame(maxWidth: .infinity)
                            .padding(.top, 2)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - All Lines

    private var allLinesSection: some View {
        let shown = showAllLines ? allLines : Array(allLines.prefix(20))
        return VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "全部线路", trailing: allLines.isEmpty ? nil : "\(allLines.count) 条")
            if !shown.isEmpty {
                GlassCard(padding: 4, cornerRadius: 22) {
                    VStack(spacing: 0) {
                        ForEach(Array(shown.enumerated()), id: \.element.identity) { idx, line in
                            lineRow(line)
                            if idx < shown.count - 1 { Divider().padding(.leading, 14) }
                        }
                        if !showAllLines && allLines.count > 20 {
                            Divider()
                            Button { showAllLines = true } label: {
                                Text("显示全部 \(allLines.count) 条线路")
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(app.accentColor)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
        }
    }

    private func lineRow(_ line: BusLine) -> some View {
        Button { activeLine = line } label: {
            HStack(spacing: 10) {
                Text(line.name)
                    .font(.subheadline.weight(.bold))
                    .foregroundStyle(app.accentColor)
                    .frame(minWidth: 54, alignment: .leading)
                VStack(alignment: .leading, spacing: 2) {
                    Text(BusPresentation.directionLabel(line))
                        .font(.subheadline).foregroundStyle(.primary).lineLimit(1)
                    if !line.firstTime.isEmpty || !line.lastTime.isEmpty {
                        Text("首末班 \(line.firstTime) - \(line.lastTime)")
                            .font(.caption2).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 4)
                Image(systemName: "chevron.right").font(.caption2).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14).padding(.vertical, 10)
        }
        .buttonStyle(.plain)
    }

    // MARK: - Actions

    private func bootstrap() async {
        loading = true
        error = nil
        do {
            let list = try await BusClient.shared.loadCities()
            cities = list
            let savedId = UserDefaults.standard.string(forKey: cityIdKey)
            let target = list.first(where: { $0.id == savedId })
                ?? list.first(where: { $0.name == "吉安" })
                ?? list.first
            if let city = target {
                selectedCity = city
                let defaultPt = city.name == "吉安" ? ChinaCoordinates.busCampusWgs84 : nil
                currentPoint = defaultPt
                locationLabel = city.name == "吉安" ? "校园附近" : "尚未定位"
                await reloadCity(city, point: defaultPt)
            }
        } catch {
            self.error = AppError.userMessage(error)
        }
        loading = false
    }

    private func selectCity(_ city: BusCity) {
        selectedCity = city
        UserDefaults.standard.set(city.id, forKey: cityIdKey)
        showAllLines = false
        query = ""
        searchResult = BusSearchResult()
        let defaultPt = city.name == "吉安" ? ChinaCoordinates.busCampusWgs84 : nil
        currentPoint = defaultPt
        locationLabel = city.name == "吉安" ? "校园附近" : "尚未定位"
        Task { await reloadCity(city, point: defaultPt) }
    }

    private func reloadCity(_ city: BusCity, point: GeoPoint?) async {
        loading = true
        error = nil
        async let linesTask = try? BusClient.shared.loadLines(cityId: city.id)
        async let nearTask: [BusNeighbourhood]? = {
            guard let p = point, p.isValid else { return [] }
            return try? await BusClient.shared.loadNearby(cityId: city.id, lat: p.latitude, lng: p.longitude)
        }()
        if let lines = await linesTask { allLines = lines }
        if let near = await nearTask { nearbyGroups = near }
        loading = false
    }

    private func locateUser() async {
        locating = true
        let res = await CampusLocationService.shared.requestSingleFix()
        locating = false
        switch res {
        case .located(let pt):
            currentPoint = pt
            locationLabel = "当前位置"
            if let city = selectedCity { await reloadCity(city, point: pt) }
        case .denied(let msg), .unavailable(let msg):
            app.toast(msg)
            if selectedCity?.name == "吉安" {
                currentPoint = ChinaCoordinates.busCampusWgs84
                locationLabel = "校园附近"
                if let city = selectedCity { await reloadCity(city, point: currentPoint) }
            }
        }
    }

    private func scheduleSearch(_ text: String) {
        searchTask?.cancel()
        let q = text.trimmed
        guard !q.isEmpty, let cityId = selectedCity?.id else {
            searchResult = BusSearchResult()
            searching = false
            return
        }
        searching = true
        searchTask = Task {
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard !Task.isCancelled else { return }
            let res = (try? await BusClient.shared.searchPlaces(cityId: cityId, query: q)) ?? BusSearchResult()
            if !Task.isCancelled {
                searchResult = res
                searching = false
            }
        }
    }

    private func isFavorite(_ line: BusLine, cityId: String) -> Bool {
        favorites.contains { $0.cityId == cityId && $0.line.identity == line.identity }
    }

    private func toggleFavorite(_ line: BusLine, city: BusCity) {
        if let idx = favorites.firstIndex(where: { $0.cityId == city.id && $0.line.identity == line.identity }) {
            favorites.remove(at: idx)
            app.toast("已取消收藏")
        } else {
            favorites.insert(BusFavoriteLine(cityId: city.id, cityName: city.name, line: line), at: 0)
            app.toast("已收藏 \(line.name)")
        }
        DiskStore.save(favorites, name: favFile)
    }
}

// MARK: - 城市选择弹层

private struct BusCityPickerSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let cities: [BusCity]
    let selectedId: String?
    let onSelect: (BusCity) -> Void

    @State private var filter = ""

    private var shown: [BusCity] {
        let q = filter.trimmed
        if q.isEmpty { return cities }
        return cities.filter { $0.name.localizedCaseInsensitiveContains(q) || $0.pinyin.localizedCaseInsensitiveContains(q) }
    }

    var body: some View {
        NavigationStack {
            List(shown) { city in
                Button {
                    onSelect(city)
                } label: {
                    HStack {
                        Text(city.name).foregroundStyle(.primary)
                        if city.hot {
                            Text("热门").font(.caption2.weight(.bold))
                                .foregroundStyle(app.accentColor)
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(Capsule().fill(app.accentColor.opacity(0.12)))
                        }
                        Spacer()
                        if city.id == selectedId {
                            Image(systemName: "checkmark").foregroundStyle(app.accentColor)
                        }
                    }
                }
            }
            .searchable(text: $filter, prompt: "输入城市名或拼音")
            .navigationTitle("选择城市")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
            }
        }
    }
}

// MARK: - 电子站牌弹层

private struct BusStationBoardSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let city: BusCity
    let station: BusStation
    let onPickLine: (BusLine) -> Void

    @State private var board: BusStationBoard?
    @State private var loading = true
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        if loading {
                            GlassCard(padding: 20) {
                                HStack(spacing: 10) {
                                    ProgressView()
                                    Text("正在刷新电子站牌…").font(.caption).foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else if let err = error {
                            GlassCard(padding: 16) {
                                Text(err).font(.caption).foregroundStyle(.secondary)
                            }
                        } else if let b = board, !b.lines.isEmpty {
                            ForEach(b.lines) { item in
                                Button { onPickLine(item.line) } label: {
                                    GlassCard(padding: 14, cornerRadius: 20) {
                                        HStack(spacing: 10) {
                                            VStack(alignment: .leading, spacing: 3) {
                                                Text(item.line.name).font(.headline).foregroundStyle(.primary)
                                                Text(BusPresentation.directionLabel(item.line))
                                                    .font(.caption).foregroundStyle(.secondary)
                                            }
                                            Spacer()
                                            VStack(alignment: .trailing, spacing: 3) {
                                                if let first = item.arrivals.first {
                                                    Text(BusPresentation.arrivalLabel(first))
                                                        .font(.subheadline.weight(.bold))
                                                        .foregroundStyle(app.accentColor)
                                                } else {
                                                    Text(BusPresentation.statusLabel(item.line, hasArrivals: false))
                                                        .font(.caption).foregroundStyle(.secondary)
                                                }
                                                if item.arrivals.count > 1 {
                                                    Text("下趟 \(BusPresentation.arrivalLabel(item.arrivals[1]))")
                                                        .font(.caption2).foregroundStyle(.tertiary)
                                                }
                                            }
                                        }
                                    }
                                }
                                .buttonStyle(.plain)
                            }
                        } else {
                            GlassCard(padding: 18) {
                                Text("暂未获取到该站点的实时线路").font(.caption).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle(station.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { Task { await load() } } label: { Image(systemName: "arrow.clockwise") }
                }
            }
            .task { await load() }
        }
    }

    private func load() async {
        loading = true
        error = nil
        do {
            board = try await BusClient.shared.loadStationBoard(cityId: city.id, station: station)
        } catch {
            self.error = AppError.userMessage(error)
        }
        loading = false
    }
}

// MARK: - 线路详情与实时车辆弹层

private struct BusLineDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let city: BusCity
    let line: BusLine
    let point: GeoPoint?
    let isFavorite: Bool
    let onToggleFavorite: () -> Void

    @State private var detail: BusLineDetail?
    @State private var fallbackStops: [BusStop] = []
    @State private var loading = true
    @State private var error: String?

    private var activeLineInfo: BusLine { detail?.line ?? line }
    private var stops: [BusStop] { (detail?.stops.isEmpty == false ? detail?.stops : nil) ?? fallbackStops }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        headerCard
                        if let err = error {
                            GlassCard(padding: 14) { Text(err).font(.caption).foregroundStyle(.secondary) }
                        }
                        if let vehicles = detail?.vehicles, !vehicles.isEmpty {
                            vehiclesCard(vehicles)
                        }
                        stopsCard
                    }
                    .padding(16)
                }
            }
            .navigationTitle(activeLineInfo.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { onToggleFavorite() } label: {
                        Image(systemName: isFavorite ? "star.fill" : "star")
                            .foregroundStyle(isFavorite ? Color(hex: 0xF59E0B) : .primary)
                    }
                    Button { Task { await load() } } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
            .task { await load() }
        }
    }

    private var headerCard: some View {
        let info = activeLineInfo
        return GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(info.name).font(.title2.weight(.heavy))
                    Spacer()
                    Pill(
                        text: detail?.realTime == true ? "实时定位" : BusPresentation.statusLabel(info, hasArrivals: !(detail?.vehicles.isEmpty ?? true)),
                        color: detail?.realTime == true ? Color(hex: 0x16A34A) : app.accentColor
                    )
                }
                Text("\(info.start.isEmpty ? "起点" : info.start) → \(info.end.isEmpty ? "终点" : info.end)")
                    .font(.subheadline.weight(.semibold))
                HStack(spacing: 12) {
                    if !info.firstTime.isEmpty || !info.lastTime.isEmpty {
                        Label("\(info.firstTime)-\(info.lastTime)", systemImage: "clock")
                    }
                    if !info.price.isEmpty {
                        Label("票价 \(info.price)", systemImage: "yensign.circle")
                    }
                    if info.intervalMinutes > 0 {
                        Label("约 \(info.intervalMinutes) 分/班", systemImage: "timer")
                    }
                }
                .font(.caption).foregroundStyle(.secondary)
                if let note = detail?.departureNote, !note.isEmpty {
                    Text(note).font(.caption).foregroundStyle(app.accentColor)
                }
                if let tip = detail?.tip, !tip.isEmpty {
                    Text(tip).font(.caption2).foregroundStyle(.secondary)
                }
            }
        }
    }

    private func vehiclesCard(_ vehicles: [BusVehicle]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeader(title: "在途车辆", trailing: "\(vehicles.count) 辆")
            GlassCard(padding: 12, cornerRadius: 20) {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(vehicles) { v in
                        HStack(spacing: 8) {
                            Image(systemName: "bus.fill").foregroundStyle(Color(hex: 0x16A34A))
                            VStack(alignment: .leading, spacing: 2) {
                                Text(BusPresentation.vehicleHeadline(v)).font(.subheadline.weight(.semibold))
                                if !v.updatedAt.isEmpty {
                                    Text("更新：\(v.updatedAt)").font(.caption2).foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if v.nextStopOrder > 0 {
                                Text("第 \(v.nextStopOrder) 站").font(.caption2.weight(.bold)).foregroundStyle(app.accentColor)
                            }
                        }
                    }
                }
            }
        }
    }

    private var stopsCard: some View {
        let vehicleOrders = Set((detail?.vehicles ?? []).map(\.nextStopOrder))
        return VStack(alignment: .leading, spacing: 8) {
            SectionHeader(title: "沿途站点", trailing: stops.isEmpty ? nil : "\(stops.count) 站")
            if loading && stops.isEmpty {
                GlassCard(padding: 18) {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("正在加载站点与车辆位置…").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else {
                GlassCard(padding: 12, cornerRadius: 22) {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(Array(stops.enumerated()), id: \.element.identity) { idx, stop in
                            let hasBus = vehicleOrders.contains(stop.order)
                            let isNear = (detail?.nearOrder ?? 0) == stop.order && stop.order > 0
                            HStack(spacing: 12) {
                                ZStack {
                                    if idx < stops.count - 1 {
                                        Rectangle()
                                            .fill(app.accentColor.opacity(0.25))
                                            .frame(width: 2)
                                            .offset(y: 14)
                                    }
                                    Circle()
                                        .fill(hasBus ? Color(hex: 0x16A34A) : (isNear ? app.accentColor : Color.secondary.opacity(0.35)))
                                        .frame(width: hasBus || isNear ? 12 : 8, height: hasBus || isNear ? 12 : 8)
                                }
                                .frame(width: 16, height: 34)

                                Text("\(stop.order). \(stop.name)")
                                    .font(.subheadline.weight(hasBus || isNear ? .bold : .regular))
                                    .foregroundStyle(hasBus ? Color(hex: 0x16A34A) : .primary)
                                Spacer()
                                if hasBus {
                                    Pill(text: "车辆接近", icon: "bus.fill", color: Color(hex: 0x16A34A))
                                } else if isNear {
                                    Pill(text: "离我最近", color: app.accentColor)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func load() async {
        loading = true
        error = nil
        let lat = point?.latitude ?? 0
        let lng = point?.longitude ?? 0
        async let stopsTask = try? BusClient.shared.loadStops(cityId: city.id, lineId: line.id)
        do {
            detail = try await BusClient.shared.loadLineDetail(cityId: city.id, line: line, lat: lat, lng: lng)
        } catch {
            self.error = AppError.userMessage(error)
        }
        if let s = await stopsTask { fallbackStops = s }
        loading = false
    }
}
