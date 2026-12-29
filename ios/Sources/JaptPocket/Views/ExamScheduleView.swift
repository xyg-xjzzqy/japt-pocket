import SwiftUI

/// 服务端期末考试安排查询（直连自建服务 `/api/v1/exams/*`，免登录，支持一键加入倒计时）。
struct ExamScheduleView: View {
    @EnvironmentObject private var app: AppModel
    @State private var classInput = ""
    @State private var classes: [ServerExamClass] = []
    @State private var batch: ServerExamBatch?
    @State private var matchedClass = ""
    @State private var exams: [ServerExamEntry] = []
    @State private var loading = false
    @State private var error: String?
    @State private var showClassPicker = false

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    queryCard
                    if loading {
                        ProgressView("正在查询考试安排…").frame(maxWidth: .infinity).padding(.vertical, 40)
                    } else if let err = error {
                        GlassCard(padding: 16, cornerRadius: 22) {
                            Text(err).font(.subheadline).foregroundStyle(Color(hex: 0xD93025))
                        }
                    } else if !exams.isEmpty {
                        HStack {
                            SectionHeader(title: matchedClass.isEmpty ? "考试安排" : matchedClass, trailing: "\(exams.count) 场")
                            Button {
                                for e in exams { app.addCountdownFromExam(e) }
                                app.toast("已将 \(exams.count) 场考试加入倒计时")
                            } label: {
                                Text("全部加入倒计时")
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(app.accentColor)
                            }
                            .buttonStyle(.plain)
                        }
                        ForEach(exams) { exam in examCard(exam) }
                    } else if batch == nil {
                        GlassCard(padding: 18, cornerRadius: 22) {
                            Text("暂未同步到本学期考试安排表，请稍后重试或输入班级名查询。")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
            .refreshable { await queryCurrent() }
        }
        .navigationTitle("考试安排")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task {
            if classInput.isEmpty && !app.profile.className.trimmed.isEmpty {
                classInput = app.profile.className.trimmed
            }
            await loadClasses()
            if !classInput.trimmed.isEmpty {
                await queryCurrent()
            }
        }
        .sheet(isPresented: $showClassPicker) {
            ExamClassPickerSheet(classes: classes) { picked in
                classInput = picked.className
                showClassPicker = false
                Task { await queryCurrent() }
            }
            .environmentObject(app)
        }
    }

    private var queryCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    IconBadge(icon: "doc.text.magnifyingglass", color: app.accentColor, size: 40)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("期末考试安排查询").font(.headline)
                        Text(batch.map { "\($0.term.isEmpty ? "已同步考表" : $0.term) · \($0.classCount) 个班级" } ?? "支持按班级名称与学号精准匹配考场")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                HStack(spacing: 8) {
                    TextField("输入班级名，如 26计算机二(1)班", text: $classInput)
                        .font(.subheadline)
                        .submitLabel(.search)
                        .onSubmit { Task { await queryCurrent() } }
                        .padding(.horizontal, 12).padding(.vertical, 10)
                        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
                    if !classes.isEmpty {
                        Button("选班") { showClassPicker = true }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(app.accentColor)
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor.opacity(0.12)))
                            .buttonStyle(.plain)
                    }
                }
                Button("查询考试安排") {
                    Task { await queryCurrent() }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(classInput.trimmed.isEmpty || loading)
            }
        }
    }

    private func examCard(_ exam: ServerExamEntry) -> some View {
        let days = CampusTime.parseDay(exam.examDate).map { CampusTime.daysBetween($0, Date()) }
        return GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 7) {
                HStack(alignment: .top, spacing: 8) {
                    Text(exam.courseName).font(.subheadline.weight(.bold)).fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    if let d = days {
                        Pill(
                            text: d < 0 ? "已结束" : (d == 0 ? "今天" : "剩 \(d) 天"),
                            color: d < 0 ? .secondary : (d <= 3 ? Color(hex: 0xE8710A) : app.accentColor)
                        )
                    }
                }
                HStack(spacing: 10) {
                    Label([exam.examDate, exam.displayTime].filter { !$0.isEmpty }.joined(separator: " "), systemImage: "clock")
                        .font(.caption).foregroundStyle(.secondary)
                }
                if !exam.displayLocation.isEmpty {
                    Label(exam.displayLocation, systemImage: "mappin.and.ellipse")
                        .font(.caption).foregroundStyle(.secondary)
                }
                HStack {
                    let extra = [exam.teacher.isEmpty ? nil : "任课：\(exam.teacher)", exam.note.isEmpty ? nil : exam.note].compactMap { $0 }.joined(separator: " · ")
                    Text(extra.isEmpty ? exam.className : extra).font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                    Spacer()
                    Button {
                        app.addCountdownFromExam(exam)
                        app.toast("已加入倒计时")
                    } label: {
                        Label("加倒计时", systemImage: "timer")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(app.accentColor)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func loadClasses() async {
        if let res = try? await ChatAPI.shared.listServerExamClasses() {
            batch = res.batch
            classes = res.classes
        }
    }

    private func queryCurrent() async {
        let q = classInput.trimmed
        guard !q.isEmpty else { return }
        loading = true
        error = nil
        defer { loading = false }
        do {
            let res = try await ChatAPI.shared.queryServerExams(className: q, studentId: app.session.casAccount)
            batch = res.batch
            matchedClass = res.matchedClassName.isEmpty ? q : res.matchedClassName
            exams = res.exams
            if exams.isEmpty { error = "未找到「\(q)」的考试安排，可点击「选班」从列表挑选" }
        } catch {
            self.error = (error as? ChatError)?.message ?? AppError.userMessage(error)
        }
    }
}

private struct ExamClassPickerSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let classes: [ServerExamClass]
    let onSelect: (ServerExamClass) -> Void
    @State private var filter = ""

    private var filtered: [ServerExamClass] {
        let q = filter.trimmed
        guard !q.isEmpty else { return classes }
        return classes.filter { $0.className.localizedCaseInsensitiveContains(q) }
    }

    var body: some View {
        NavigationStack {
            List(filtered) { item in
                Button {
                    onSelect(item)
                } label: {
                    HStack {
                        Text(item.className).foregroundStyle(.primary)
                        Spacer()
                        Text("\(item.examCount) 场").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .searchable(text: $filter, prompt: "搜索班级名称")
            .navigationTitle("选择班级")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("关闭") { dismiss() } }
            }
        }
    }
}
