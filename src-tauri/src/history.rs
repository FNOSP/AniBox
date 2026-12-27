//! 本地播放历史与观影统计门面入口。
//! 子模块按职责拆至 history/{store,days,merge,tests}.rs。

mod days;
mod merge;
mod store;
#[cfg(test)]
mod tests;

pub use days::{heat_days, load_days, migrate_days_from_history, migrate_legacy_electron_days};
pub use merge::{
    aggregate_by_series, enrich_series, enrich_series_continue, episode_label, merge,
    parse_trim_ids, pick_img, report_data, visible_in_history,
};
pub use store::{
    backfill_session, get_rating, load, load_ratings, now_ms, record, series_key_from_parts,
    set_rating, update_episode, update_progress, MyRating, WatchRecord,
};
