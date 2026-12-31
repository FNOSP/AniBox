use super::geometry::*;
use super::lifecycle::*;

#[test]
fn win_rect_formats_positive_and_negative_monitor_coords() {
    let main_mon = WinRect {
        left: 120,
        top: 80,
        right: 1560,
        bottom: 980,
    };
    assert_eq!(main_mon.to_mpv_geometry(), "1440x900+120+80");

    // 左侧副屏：X 坐标为负，mpv --geometry 必须直接写 `-1600` 而非 `+-1600`
    let left_mon = WinRect {
        left: -1600,
        top: 50,
        right: -160,
        bottom: 950,
    };
    assert_eq!(left_mon.to_mpv_geometry(), "1440x900-1600+50");
}

#[test]
fn win_rect_rejects_minimized_fake_coords_and_tiny_boxes() {
    let minimized = WinRect {
        left: -32000,
        top: -32000,
        right: -31840,
        bottom: -31972,
    };
    assert!(!minimized.is_valid());
    let tiny = WinRect {
        left: 0,
        top: 0,
        right: 50,
        bottom: 50,
    };
    assert!(!tiny.is_valid());
}

#[test]
fn compute_play_rect_matches_16_9_and_centers_on_main_window() {
    // 默认主窗 1440x900 (16:10) → 播放窗同宽 1440x810 (16:9)，上下对称缩进 45px 零黑边
    let main = WinRect {
        left: 240,
        top: 90,
        right: 1680,
        bottom: 990,
    };
    let wa = WinRect {
        left: 0,
        top: 0,
        right: 1920,
        bottom: 1040,
    };
    let play = compute_play_rect(main, Some(wa));
    assert_eq!(play.width(), 1440);
    assert_eq!(play.height(), 810);
    assert_eq!(play.left, 240);
    assert_eq!(play.top, 135);
    assert_eq!(play.center(), main.center());
}

#[test]
fn startup_args_use_16_9_geometry_and_keep_native_keepaspect() {
    let snap = WindowSnapshot {
        rect: WinRect {
            left: 100,
            top: 60,
            right: 1540,
            bottom: 960,
        },
        normal_rect: None,
        work_area: Some(WinRect {
            left: 0,
            top: 0,
            right: 1920,
            bottom: 1040,
        }),
        maximized: false,
    };
    let args = mpv_startup_args(Some(snap));
    assert!(!args.iter().any(|a| a.contains("no-keepaspect-window")));
    assert!(args.contains(&"--script-opts-append=anibox_integrated-enabled=yes".to_string()));
    assert!(args.contains(&"--geometry=1440x810+100+105".to_string()));
    assert!(args.contains(&"--autofit-larger=94%x94%".to_string()));
    assert!(!args.iter().any(|a| a.contains("window-maximized")));
}

#[test]
fn fit_within_area_scales_oversized_4k_and_portrait_proportionally() {
    let wa = WinRect {
        left: 0,
        top: 0,
        right: 1920,
        bottom: 1040,
    };
    // 4K 16:9 在 1080p 工作区内等比收边，保证顶栏 ✗ 与底栏导航条不掉出屏幕
    let (w4k, h4k) = WinRect::fit_within_area(3840, 2160, Some(wa));
    assert!(w4k <= 1844 && h4k <= 999);
    assert!((w4k as f64 / h4k as f64 - 16.0 / 9.0).abs() < 0.02);

    // 9:16 竖屏（1080x1920）在 1080p 工作区内按高度等比收边
    let (wv, hv) = WinRect::fit_within_area(1080, 1920, Some(wa));
    assert!(wv <= 1844 && hv <= 999);
    assert!((wv as f64 / hv as f64 - 9.0 / 16.0).abs() < 0.02);

    // 正常尺寸不缩放
    assert_eq!(WinRect::fit_within_area(1280, 720, Some(wa)), (1280, 720));
}

#[test]
fn startup_args_preserve_maximized_state_and_monitor_anchor() {
    let snap = WindowSnapshot {
        rect: WinRect {
            left: 1920,
            top: 0,
            right: 3840,
            bottom: 1040,
        },
        normal_rect: Some(WinRect {
            left: 2000,
            top: 80,
            right: 3440,
            bottom: 980,
        }),
        work_area: Some(WinRect {
            left: 1920,
            top: 0,
            right: 3840,
            bottom: 1040,
        }),
        maximized: true,
    };
    let args = mpv_startup_args(Some(snap));
    assert!(args.contains(&"--window-maximized=yes".to_string()));
    assert!(args.contains(&"--geometry=1920x1040+1920+0".to_string()));
}

#[test]
fn restore_centers_original_main_size_at_dragged_mpv_position() {
    // 播放窗（如 21:9 电影 1440x600）被拖到新中心 (1220, 600)
    let dragged = WinRect {
        left: 500,
        top: 300,
        right: 1940,
        bottom: 900,
    };
    let old = WinRect {
        left: 100,
        top: 100,
        right: 1540,
        bottom: 1000,
    };
    let wa = WinRect {
        left: 0,
        top: 0,
        right: 2560,
        bottom: 1400,
    };
    let target = resolve_restore_target(
        Some(dragged),
        false,
        false,
        false,
        Some(old),
        Some(old),
        false,
        Some((1440, 900)),
        Some(wa),
    );
    // 恢复主窗应维持 1440x900 原始舒适比例，且居中于拖动后的新位置 (1220, 600)
    assert_eq!(
        target,
        RestoreTarget::Normal(WinRect {
            left: 500,
            top: 150,
            right: 1940,
            bottom: 1050,
        })
    );
}

#[test]
fn restore_ignores_fullscreen_rect_and_returns_to_pre_fullscreen_geometry() {
    let fullscreen_rect = WinRect {
        left: 0,
        top: 0,
        right: 3840,
        bottom: 2160,
    };
    let pre_fs = WinRect {
        left: 240,
        top: 120,
        right: 1680,
        bottom: 930,
    };
    let wa = WinRect {
        left: 0,
        top: 0,
        right: 3840,
        bottom: 2100,
    };
    let target = resolve_restore_target(
        Some(fullscreen_rect),
        false,
        false,
        true,
        Some(pre_fs),
        Some(pre_fs),
        false,
        Some((1440, 900)),
        Some(wa),
    );
    assert_eq!(
        target,
        RestoreTarget::Normal(WinRect {
            left: 240,
            top: 75,
            right: 1680,
            bottom: 975,
        })
    );

    // 若进入全屏前是最大化态，退播应恢复最大化而非普通窗
    let target_max = resolve_restore_target(
        Some(fullscreen_rect),
        false,
        false,
        true,
        Some(pre_fs),
        Some(pre_fs),
        true,
        Some((1440, 900)),
        Some(wa),
    );
    assert_eq!(
        target_max,
        RestoreTarget::Maximized {
            anchor_rect: Some(pre_fs),
            normal_rect: Some(WinRect {
                left: 240,
                top: 75,
                right: 1680,
                bottom: 975,
            }),
        }
    );
}

#[test]
fn restore_ignores_minimized_fake_rect() {
    let fake = WinRect {
        left: -32000,
        top: -32000,
        right: -31840,
        bottom: -31972,
    };
    let tracked = WinRect {
        left: 300,
        top: 150,
        right: 1740,
        bottom: 1050,
    };
    let target = resolve_restore_target(
        Some(fake),
        false,
        true,
        false,
        Some(tracked),
        Some(tracked),
        false,
        None,
        None,
    );
    assert_eq!(target, RestoreTarget::Normal(tracked));
}

#[test]
fn clear_stale_session_preserves_entering_seq_and_phase() {
    // 回归测试：第二次起播时若旧一体会话已死，launch_mpv 清理旧句柄绝不能破坏本轮 begin_enter 的 seq/phase
    let saved_seq = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.seq = g.seq.wrapping_add(1);
        g.phase = Phase::Entering;
        g.mpv_pid = Some(99999);
        g.mpv_hwnd = Some(12345);
        g.seq
    };
    clear_stale_session();
    {
        let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        assert_eq!(g.seq, saved_seq);
        assert_eq!(g.phase, Phase::Entering);
        assert_eq!(g.mpv_pid, None);
        assert_eq!(g.mpv_hwnd, None);
    }
    reset_and_stop_hook();
}

#[test]
fn startup_window_rect_is_16_9_and_60_percent_centered() {
    // 4K 屏 (3840x2160, 任务栏 72px) → 2304x1296（逻辑 1536x864 @150%）严格 16:9，居中于工作区
    let wa_4k = WinRect {
        left: 0,
        top: 0,
        right: 3840,
        bottom: 2088,
    };
    let r4k = compute_startup_window_rect((3840, 2160), wa_4k);
    assert_eq!(r4k.width(), 2304);
    assert_eq!(r4k.height(), 1296);
    assert_eq!(r4k.center(), wa_4k.center());

    // 2K 屏 (2560x1440, 任务栏 48px) → 1536x864 严格 16:9，居中于工作区
    let wa_2k = WinRect {
        left: 0,
        top: 0,
        right: 2560,
        bottom: 1392,
    };
    let r2k = compute_startup_window_rect((2560, 1440), wa_2k);
    assert_eq!(r2k.width(), 1536);
    assert_eq!(r2k.height(), 864);
    assert_eq!(r2k.center(), wa_2k.center());

    // 1080p 屏 (1920x1080, 任务栏 40px) → 保底 1280x720 严格 16:9，居中于工作区
    let wa_1080 = WinRect {
        left: 0,
        top: 0,
        right: 1920,
        bottom: 1040,
    };
    let r1080 = compute_startup_window_rect((1920, 1080), wa_1080);
    assert_eq!(r1080.width(), 1280);
    assert_eq!(r1080.height(), 720);
    assert_eq!(r1080.center(), wa_1080.center());

    // 21:9 带鱼屏 (3440x1440) → 受 60% 高度 864 约束，内切严格 16:9 = 1536x864
    let wa_uw = WinRect {
        left: 0,
        top: 0,
        right: 3440,
        bottom: 1400,
    };
    let ruw = compute_startup_window_rect((3440, 1440), wa_uw);
    assert_eq!(ruw.width(), 1536);
    assert_eq!(ruw.height(), 864);
    assert_eq!(ruw.center(), wa_uw.center());

    // 16:10 屏 (2560x1600) → 宽 60% = 1536，严格 16:9 = 1536x864
    let wa_1610 = WinRect {
        left: 0,
        top: 0,
        right: 2560,
        bottom: 1540,
    };
    let r1610 = compute_startup_window_rect((2560, 1600), wa_1610);
    assert_eq!(r1610.width(), 1536);
    assert_eq!(r1610.height(), 864);
    assert_eq!(r1610.center(), wa_1610.center());
}
