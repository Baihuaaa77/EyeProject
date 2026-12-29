import SwiftUI
import UIKit

struct LabHome: View {
    @EnvironmentObject var store: StrabismusLabStore
    @State private var settings = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("StrabismusLab").font(LabFont.title)
                        Text("斜视研究采集工作台").font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                    }
                    Spacer()
                    Button { settings = true } label: {
                        Image(systemName: "slider.horizontal.3").font(LabFont.section)
                            .frame(width: 44, height: 44)
                            .background(LabPalette.surface, in: Circle())
                    }.accessibilityLabel("语音与辅助设置")
                }
                if store.cameraError != nil { LabCameraNotice() }

                Button { store.openQuickNear() } label: {
                    VStack(alignment: .leading, spacing: 14) {
                        HStack {
                            Image(systemName: "viewfinder").font(LabFont.title)
                            Spacer()
                            Text("33 cm  ·  8 s").font(LabFont.metricMono)
                        }.foregroundColor(LabPalette.accent)
                        VStack(alignment: .leading, spacing: 7) {
                            Text("看近采集").font(LabFont.title)
                            Text("盯住一个小点，保持自然眨眼").font(LabFont.body)
                                .foregroundColor(LabPalette.inkSecondary)
                        }
                        HStack {
                            Text("准备测量")
                            Spacer()
                            Image(systemName: "arrow.right")
                        }.font(LabFont.section).foregroundColor(LabPalette.onAccent)
                            .padding(.horizontal, 16).frame(minHeight: 48)
                            .background(LabPalette.accent, in: RoundedRectangle(cornerRadius: 13))
                    }
                    .padding(18)
                    .background(LinearGradient(colors: [LabPalette.accentSoft, LabPalette.surface],
                                               startPoint: .topLeading, endPoint: .bottomTrailing),
                                in: RoundedRectangle(cornerRadius: 21))
                    .overlay(RoundedRectangle(cornerRadius: 21).stroke(LabPalette.accent.opacity(0.35)))
                }
                Button { store.openFullScreenCoded() } label: {
                    HStack(spacing: 14) {
                        Image(systemName: "rectangle.grid.2x2.fill").font(LabFont.title)
                            .foregroundColor(LabPalette.caution)
                            .frame(width: 46, height: 46)
                            .background(LabPalette.caution.opacity(0.12), in: RoundedRectangle(cornerRadius: 14))
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 5) {
                            Text("全屏编码实验").font(LabFont.section)
                            Text("3×2 区块 · 33 cm · 8 秒 · 仅科研验证")
                                .font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                    }
                    .padding(16)
                    .background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 18))
                    .overlay(RoundedRectangle(cornerRadius: 18).stroke(LabPalette.caution.opacity(0.35)))
                }
                VStack(spacing: 12) {
                    row("内部采集", "多灯、按需补灯与配对实验", "square.grid.2x2", LabPalette.accent) {
                        store.openDatasetSetup()
                    }
                    row("台架实验", "模型眼、转角与光码对照", "scope", LabPalette.caution) {
                        store.openDatasetSetup(bench: true)
                    }
                    row("临床采集", "流程试运行 · 看近与看远", "cross.case", LabPalette.verified,
                        store.openClinical)
                }
                VStack(spacing: 0) {
                    utility("样本与导出", "tray.full", "\(store.datasetSamples.count) 条") {
                        store.openInventory()
                    }
                    Divider().overlay(LabPalette.hairline)
                    utility("测量报告", "chart.bar.doc.horizontal", "\(store.history.count) 份", store.openHistory)
                    Divider().overlay(LabPalette.hairline)
                    utility("光学校验与自定义协议", "slider.horizontal.3", "") { store.destination = .console }
                }.padding(.horizontal, 16).background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 16))
            }
            .padding(.horizontal, 18).padding(.vertical, 20)
        }
        .foregroundColor(LabPalette.inkPrimary).background(LabPalette.canvas.ignoresSafeArea())
        .buttonStyle(.plain)
        .sheet(isPresented: $settings) { LabAssistance(feedback: store.feedback) }
    }

    private func row(_ title: String, _ subtitle: String, _ icon: String, _ color: Color,
                     _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: icon).font(LabFont.title).foregroundColor(color)
                    .frame(width: 46, height: 46).background(color.opacity(0.12), in: RoundedRectangle(cornerRadius: 14))
                VStack(alignment: .leading, spacing: 6) {
                    Text(title).font(LabFont.section)
                    Text(subtitle).font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                }
                Spacer()
                Image(systemName: "chevron.right").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
            }.padding(16).background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 18))
        }
    }

    private func utility(_ title: String, _ icon: String, _ count: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon).frame(width: 22).foregroundColor(LabPalette.accent)
                Text(title)
                Spacer()
                Text(count).font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                Image(systemName: "chevron.right").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
            }.font(LabFont.body).frame(minHeight: 52).contentShape(Rectangle())
        }
    }
}

struct LabCameraNotice: View {
    @EnvironmentObject var store: StrabismusLabStore
    var body: some View {
        HStack {
            Text(store.cameraError ?? "请允许使用前置相机").font(LabFont.body).foregroundColor(LabPalette.caution)
            Spacer()
            Button("打开设置") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }.font(LabFont.section).foregroundColor(LabPalette.accent).frame(minHeight: 44)
        }
    }
}

private struct LabAssistance: View {
    @ObservedObject var feedback: StrabismusLabFeedback
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Text("语音与辅助").font(LabFont.title)
                Spacer()
                Button("完成") { dismiss() }.frame(minHeight: 44)
            }
            Toggle("中文语音引导", isOn: $feedback.voiceEnabled)
            Toggle("提示音与触感反馈", isOn: $feedback.soundHapticsEnabled)
            Button {
                feedback.activateSession()
                feedback.play(.confirm)
                feedback.speak("请看蓝色小点。白灯闪烁时，继续看小点。")
            } label: {
                Label("试听与测试触感", systemImage: "speaker.wave.2").frame(maxWidth: .infinity, minHeight: 48)
            }.background(LabPalette.accentSoft, in: RoundedRectangle(cornerRadius: 12))
            .disabled(!feedback.voiceEnabled && !feedback.soundHapticsEnabled)
            Spacer()
        }.padding(22).font(LabFont.section).tint(LabPalette.accent)
            .background(LabPalette.canvas.ignoresSafeArea()).presentationDetents([.medium, .large])
            .onDisappear { feedback.deactivateSession() }
    }
}

struct ClinicalSetup: View {
    @EnvironmentObject var store: StrabismusLabStore
    var body: some View {
        VStack(spacing: 12) {
            HStack {
                Button(action: store.backToConsole) {
                    Image(systemName: "chevron.left").frame(width: 44, height: 44)
                }.accessibilityLabel("回到首页")
                Text(store.fullScreenCoded ? "全屏编码实验" : (store.quickNear ? "看近采集" : "临床采集")).font(LabFont.title)
                Spacer()
                Text(store.fullScreenCoded ? "3×2 · 33 cm · 8 秒" : (store.quickNear ? "33 cm · 8 秒" : "流程试运行"))
                    .font(LabFont.caption).foregroundColor(LabPalette.caution)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if !store.cameraAuthorized { LabCameraNotice() }
                    Text(store.fullScreenCoded ? "竖放手机，保持 33 ± 3 cm，注视中央蓝点。对准后点击开始，倒计时 5 秒后背景会明暗交替，如有不适可随时点右上角结束。" :
                         store.quickNear ? "竖放手机，双眼距屏幕约 33 cm。进入对准后，位置稳定就会自动开始。" :
                         "手机全程距眼睛 33 cm。请先在 6 m 处布置远距视标。")
                        .font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                    if !store.quickNear && !store.fullScreenCoded {
                        VStack(alignment: .leading, spacing: 16) {
                            step("01", "近距固视", "看白灯中央的小蓝点 · 8 秒")
                            step("02", "远距固视", "看 6 m 外视标 · 8 秒")
                        }.padding(16).background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 16))
                    }
                    Text("受试者编号").font(LabFont.section)
                    TextField("匿名编号", text: Binding(get: { store.config.subjectId },
                        set: { v in store.updateConfig { copyConfig($0, subjectId: v) } }))
                        .textFieldStyle(.roundedBorder).autocorrectionDisabled()
                    Picker("矫正方式", selection: Binding(get: { store.config.glassesState },
                        set: { v in store.updateConfig { copyConfig($0, glassesState: v) } })) {
                        ForEach(["裸眼", "框架眼镜", "隐形眼镜"], id: \.self) { Text($0).tag($0) }
                    }.pickerStyle(.segmented)
                    if store.invalidPilot {
                        Text("本批编号为 P16-G01 至 G04 或 P16-N01 至 N04")
                            .font(LabFont.body).foregroundColor(LabPalette.caution)
                    } else if let step = store.pilot {
                        VStack(alignment: .leading, spacing: 9) {
                            Text(store.historyLoading ? "正在核对已录条目" : step.title).font(LabFont.section)
                            Text(step.order).font(LabFont.metricMono).foregroundColor(LabPalette.accent)
                            if !step.finished && store.config.glassesState != step.correction {
                                Text("请核对编号和矫正方式，本组为" + step.correction)
                                    .font(LabFont.body).foregroundColor(LabPalette.caution)
                            } else {
                                Text(step.instruction).font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                            .padding(16).background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 16))
                    } else if !store.fullScreenCoded {
                        if store.quickNear {
                            Picker("灯位", selection: $store.fixedDual) {
                                Text("固定双灯").tag(true)
                                Text("中心单灯").tag(false)
                            }.pickerStyle(.segmented).frame(minHeight: 44)
                        }
                        Toggle("加做遮盖对照（可选）", isOn: Binding(
                            get: { store.config.includeCover },
                            set: { flag in store.updateConfig { copyConfig($0, includeCover: flag) } }
                        )).font(LabFont.body)
                        if store.config.includeCover {
                            Text("请准备不透光的小卡片，按语音遮住右眼、移开，再换左眼。")
                                .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                        }
                    }
                    TextField(store.quickNear ? "眼镜编号或备注（选填）" : "参考检查与备注（选填）", text: Binding(get: { store.config.clinicalNote },
                        set: { v in store.updateConfig { copyConfig($0, clinicalNote: v) } }))
                        .textFieldStyle(.roundedBorder)
                    LabFeedbackControlBar(feedback: store.feedback)
                    Text("本机保存报告、诊断视频与灰度眼区，仅供研究。")
                        .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                }
            }.scrollDismissesKeyboard(.interactively)
            let ready = store.cameraAuthorized && store.cameraError == nil && store.pilotReady &&
                !store.config.subjectId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            Button(action: store.startCapture) {
                Label("进入对准", systemImage: "viewfinder").font(LabFont.section)
                    .foregroundColor(LabPalette.onAccent).frame(maxWidth: .infinity, minHeight: 52)
                    .background(ready ? LabPalette.accent : LabPalette.inkTertiary, in: RoundedRectangle(cornerRadius: 14))
            }.disabled(!ready)
        }
        .padding(16).tint(LabPalette.accent).foregroundColor(LabPalette.inkPrimary)
        .background(LabPalette.canvas.ignoresSafeArea())
    }

    private func step(_ number: String, _ title: String, _ caption: String) -> some View {
        HStack(spacing: 14) {
            Text(number).font(LabFont.metricMono).foregroundColor(LabPalette.accent)
            VStack(alignment: .leading, spacing: 5) {
                Text(title).font(LabFont.section)
                Text(caption).font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
            }
            Spacer()
        }
    }
}
