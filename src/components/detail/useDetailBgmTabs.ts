import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type MutableRefObject,
} from "react";
import { invoke } from "@tauri-apps/api/core";
import { BGM_PAGE, bgmList } from "./helpers";
import type {
  BgmCharacter,
  BgmComment,
  BgmMatch,
  BgmPerson,
  BgmRelated,
  BgmReview,
} from "../../types";

/**
 * 详情页 Bangumi 4 个懒加载分栏（评论 / 吐槽 / 角色与制作人员 / 关联条目）与安全翻页。
 * 由 bgmEpochRef 保护翻页与切换竞态。
 */
export function useDetailBgmTabs({
  tab,
  guid,
  bgmSeasonKey,
  mountedRef,
  bgmRef,
  bgmEpochRef,
  resolveBgm,
  onBgmProbed,
}: {
  tab: string;
  guid: string;
  bgmSeasonKey: string;
  mountedRef: MutableRefObject<boolean>;
  bgmRef: MutableRefObject<BgmMatch | null>;
  bgmEpochRef: MutableRefObject<number>;
  resolveBgm: (forceMatch?: boolean) => Promise<BgmMatch | null>;
  onBgmProbed: () => void;
}) {
  const [comments, setComments] = useState<BgmComment[]>([]);
  const [commentsErr, setCommentsErr] = useState("");
  const [commentsBusy, setCommentsBusy] = useState(false);
  const [commentsMoreBusy, setCommentsMoreBusy] = useState(false);
  const [commentsDone, setCommentsDone] = useState(false);
  const [commentsNonce, setCommentsNonce] = useState(0);
  const commentsOffset = useRef(0);
  const commentsBusyRef = useRef(false);
  const commentsDoneRef = useRef(false);

  const [reviews, setReviews] = useState<BgmReview[]>([]);
  const [reviewsErr, setReviewsErr] = useState("");
  const [reviewsBusy, setReviewsBusy] = useState(false);
  const [reviewsMoreBusy, setReviewsMoreBusy] = useState(false);
  const [reviewsDone, setReviewsDone] = useState(false);
  const [reviewsNonce, setReviewsNonce] = useState(0);
  const reviewsOffset = useRef(0);
  const reviewsBusyRef = useRef(false);
  const reviewsDoneRef = useRef(false);

  const [chars, setChars] = useState<BgmCharacter[]>([]);
  const [persons, setPersons] = useState<BgmPerson[]>([]);
  const [moreErr, setMoreErr] = useState("");
  const [moreBusy, setMoreBusy] = useState(false);
  const [moreNonce, setMoreNonce] = useState(0);
  const [moreProbed, setMoreProbed] = useState(false);
  const moreLoadedRef = useRef(false);

  const [related, setRelated] = useState<BgmRelated[]>([]);
  const [relatedErr, setRelatedErr] = useState("");
  const [relatedBusy, setRelatedBusy] = useState(false);
  const [relatedNonce, setRelatedNonce] = useState(0);
  const relatedLoadedRef = useRef(false);

  const resetAllTabs = useCallback(() => {
    commentsOffset.current = 0;
    commentsDoneRef.current = false;
    commentsBusyRef.current = false;
    setComments([]);
    setCommentsErr("");
    setCommentsBusy(false);
    setCommentsMoreBusy(false);
    setCommentsDone(false);

    reviewsOffset.current = 0;
    reviewsDoneRef.current = false;
    reviewsBusyRef.current = false;
    setReviews([]);
    setReviewsErr("");
    setReviewsBusy(false);
    setReviewsMoreBusy(false);
    setReviewsDone(false);

    moreLoadedRef.current = false;
    setChars([]);
    setPersons([]);
    setMoreErr("");
    setMoreBusy(false);
    setMoreProbed(false);

    relatedLoadedRef.current = false;
    setRelated([]);
    setRelatedErr("");
    setRelatedBusy(false);
  }, []);

  /* 懒加载：评论（长影评） */
  useEffect(() => {
    if (tab !== "reviews") return;
    if (reviewsOffset.current > 0) return;
    let alive = true;
    (async () => {
      reviewsBusyRef.current = true;
      setReviewsBusy(true);
      setReviewsErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
          onBgmProbed();
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const r = await invoke<{ data?: BgmReview[] }>("bgm_reviews", {
          id: m.subject_id,
          offset: 0,
          limit: BGM_PAGE,
        });
        const list = Array.isArray(r?.data) ? r.data : [];
        if (!alive) return;
        reviewsOffset.current = list.length;
        setReviews(list);
        if (list.length === 0) {
          reviewsDoneRef.current = true;
          setReviewsDone(true);
        }
      } catch (e) {
        if (alive) {
          onBgmProbed();
          setReviewsErr(String(e));
        }
      } finally {
        reviewsBusyRef.current = false;
        if (alive) setReviewsBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, reviewsNonce, guid, bgmSeasonKey, bgmRef, resolveBgm, onBgmProbed]);

  /* 懒加载：吐槽（comments / community 页共用） */
  useEffect(() => {
    if (tab !== "comments" && tab !== "community") return;
    if (commentsOffset.current > 0) return;
    let alive = true;
    (async () => {
      commentsBusyRef.current = true;
      setCommentsBusy(true);
      setCommentsErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
          onBgmProbed();
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const r = await invoke<{ data?: BgmComment[] }>("bgm_comments", {
          id: m.subject_id,
          offset: 0,
          limit: BGM_PAGE,
        });
        const list = Array.isArray(r?.data) ? r.data : [];
        if (!alive) return;
        commentsOffset.current = list.length;
        setComments(list);
        if (list.length === 0) {
          commentsDoneRef.current = true;
          setCommentsDone(true);
        }
      } catch (e) {
        if (alive) {
          onBgmProbed();
          setCommentsErr(String(e));
        }
      } finally {
        commentsBusyRef.current = false;
        if (alive) setCommentsBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, commentsNonce, guid, bgmSeasonKey, bgmRef, resolveBgm, onBgmProbed]);

  /* 懒加载：更多（BGM 角色 + 制作人员） */
  useEffect(() => {
    if (tab !== "more") return;
    if (moreLoadedRef.current) return;
    let alive = true;
    (async () => {
      setMoreBusy(true);
      setMoreErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const [cr, pr] = await Promise.all([
          invoke<BgmCharacter[]>("bgm_characters", { id: m.subject_id }),
          invoke<BgmPerson[]>("bgm_persons", { id: m.subject_id }),
        ]);
        if (!alive) return;
        setChars(bgmList<BgmCharacter>(cr));
        setPersons(bgmList<BgmPerson>(pr));
        moreLoadedRef.current = true;
      } catch (e) {
        if (alive) setMoreErr(String(e));
      } finally {
        if (alive) {
          setMoreBusy(false);
          setMoreProbed(true);
        }
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, moreNonce, guid, bgmSeasonKey, bgmRef, resolveBgm]);

  /* 懒加载：关联条目 */
  useEffect(() => {
    if (tab !== "related") return;
    if (relatedLoadedRef.current) return;
    let alive = true;
    (async () => {
      setRelatedBusy(true);
      setRelatedErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const r = await invoke<BgmRelated[]>("bgm_related", { id: m.subject_id });
        if (!alive) return;
        setRelated(bgmList<BgmRelated>(r));
        relatedLoadedRef.current = true;
      } catch (e) {
        if (alive) setRelatedErr(String(e));
      } finally {
        if (alive) setRelatedBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, relatedNonce, guid, bgmSeasonKey, bgmRef, resolveBgm]);

  const loadMoreReviews = useCallback(async () => {
    const m = bgmRef.current;
    if (!m || reviewsBusyRef.current || reviewsDoneRef.current) return;
    const epoch = bgmEpochRef.current;
    reviewsBusyRef.current = true;
    setReviewsMoreBusy(true);
    setReviewsErr("");
    try {
      const r = await invoke<{ data?: BgmReview[] }>("bgm_reviews", {
        id: m.subject_id,
        offset: reviewsOffset.current,
        limit: BGM_PAGE,
      });
      if (epoch !== bgmEpochRef.current || !mountedRef.current) return;
      const list = Array.isArray(r?.data) ? r.data : [];
      reviewsOffset.current += list.length;
      setReviews((prev) => [...prev, ...list]);
      if (list.length === 0) {
        reviewsDoneRef.current = true;
        setReviewsDone(true);
      }
    } catch (e) {
      if (epoch === bgmEpochRef.current && mountedRef.current) setReviewsErr(String(e));
    } finally {
      if (epoch === bgmEpochRef.current) {
        reviewsBusyRef.current = false;
        if (mountedRef.current) setReviewsMoreBusy(false);
      }
    }
  }, [bgmEpochRef, bgmRef, mountedRef]);

  const loadMoreComments = useCallback(async () => {
    const m = bgmRef.current;
    if (!m || commentsBusyRef.current || commentsDoneRef.current) return;
    const epoch = bgmEpochRef.current;
    commentsBusyRef.current = true;
    setCommentsMoreBusy(true);
    setCommentsErr("");
    try {
      const r = await invoke<{ data?: BgmComment[] }>("bgm_comments", {
        id: m.subject_id,
        offset: commentsOffset.current,
        limit: BGM_PAGE,
      });
      if (epoch !== bgmEpochRef.current || !mountedRef.current) return;
      const list = Array.isArray(r?.data) ? r.data : [];
      commentsOffset.current += list.length;
      setComments((prev) => [...prev, ...list]);
      if (list.length === 0) {
        commentsDoneRef.current = true;
        setCommentsDone(true);
      }
    } catch (e) {
      if (epoch === bgmEpochRef.current && mountedRef.current) setCommentsErr(String(e));
    } finally {
      if (epoch === bgmEpochRef.current) {
        commentsBusyRef.current = false;
        if (mountedRef.current) setCommentsMoreBusy(false);
      }
    }
  }, [bgmEpochRef, bgmRef, mountedRef]);

  const retryReviews = useCallback(() => {
    if (reviews.length > 0) {
      setReviewsErr("");
      void loadMoreReviews();
    } else {
      setReviewsNonce((n) => n + 1);
    }
  }, [reviews.length, loadMoreReviews]);

  const retryComments = useCallback(() => {
    if (comments.length > 0) {
      setCommentsErr("");
      void loadMoreComments();
    } else {
      setCommentsNonce((n) => n + 1);
    }
  }, [comments.length, loadMoreComments]);

  const retryMore = useCallback(() => setMoreNonce((n) => n + 1), []);
  const retryRelated = useCallback(() => setRelatedNonce((n) => n + 1), []);

  const relatedGroups = useMemo(() => {
    const map = new Map<string, BgmRelated[]>();
    for (const r of related) {
      const k = String(r.relation || "其它").trim() || "其它";
      const arr = map.get(k);
      if (arr) arr.push(r);
      else map.set(k, [r]);
    }
    return [...map.entries()].map(([relation, items]) => ({ relation, items }));
  }, [related]);

  return {
    comments,
    commentsErr,
    commentsBusy,
    commentsMoreBusy,
    commentsDone,
    loadMoreComments,
    retryComments,
    reviews,
    reviewsErr,
    reviewsBusy,
    reviewsMoreBusy,
    reviewsDone,
    loadMoreReviews,
    retryReviews,
    chars,
    persons,
    moreErr,
    moreBusy,
    moreProbed,
    retryMore,
    related,
    relatedGroups,
    relatedErr,
    relatedBusy,
    retryRelated,
    resetAllTabs,
  };
}
