/* 电视看护 · UI 设计稿预览
   1) 把 1920×1080 的画布按容器宽度等比缩放
   2) 点击任意画面进入全屏试玩，方向键移动焦点、Enter 确认
   —— 只影响预览，不涉及任何产品代码 */
(() => {
  "use strict";

  const SCALE_W = 1920;
  const SCALE_H = 1080;

  const frames = [...document.querySelectorAll(".frame")];
  const lightbox = document.getElementById("lightbox");
  const lbTv = document.getElementById("lbTv");
  const lbName = document.getElementById("lbName");
  const lbPills = document.getElementById("lbPills");
  const lbClose = document.getElementById("lbClose");

  const pages = frames.map((frame, i) => ({
    id: frame.dataset.screen,
    index: i,
    title: frame.querySelector("figcaption h4").textContent.trim(),
    frame
  }));

  /* ---------- 缩放 ---------- */

  const fitGallery = () => {
    frames.forEach((frame) => {
      const tv = frame.querySelector(".tv");
      const stage = tv.querySelector(".tv-screen");
      if (!stage || stage.parentElement !== tv) return;
      const scale = tv.clientWidth / SCALE_W;
      stage.style.transform = `scale(${scale})`;
    });
  };

  const fitLightbox = () => {
    const stage = lbTv.querySelector(".tv-screen");
    if (!stage) return;
    const head = document.querySelector(".lb-head");
    const foot = document.querySelector(".lb-foot");
    const chrome = (head ? head.offsetHeight : 60) + (foot ? foot.offsetHeight : 30) + 56;
    const availW = window.innerWidth - 56;
    const availH = Math.max(240, window.innerHeight - chrome);
    const scale = Math.max(0.1, Math.min(availW / SCALE_W, availH / SCALE_H));
    lbTv.style.width = Math.round(SCALE_W * scale) + "px";
    lbTv.style.height = Math.round(SCALE_H * scale) + "px";
    stage.style.transform = `scale(${scale})`;
  };

  const fitAll = () => {
    fitGallery();
    fitLightbox();
  };

  if ("ResizeObserver" in window) {
    const ro = new ResizeObserver(fitAll);
    frames.forEach((f) => ro.observe(f.querySelector(".tv")));
  }
  window.addEventListener("resize", fitAll);
  fitAll();

  /* ---------- 焦点模型 ---------- */

  let focusedEl = null;

  const focusables = () => {
    const stage = lbTv.querySelector(".tv-screen");
    if (!stage) return [];
    return [...stage.querySelectorAll(".f")].filter(
      (el) => el.offsetParent !== null && !el.closest(".dimmed")
    );
  };

  const setFocus = (el) => {
    if (!el) return;
    focusables().forEach((x) => x.classList.remove("is-focus"));
    el.classList.add("is-focus");
    focusedEl = el;
    const stage = lbTv.querySelector(".tv-screen");
    if (stage) stage.dataset.focused = "1";
  };

  const focusFirst = () => {
    const list = focusables();
    if (!list.length) return;
    const preferred = list.find((el) => el.classList.contains("is-focus")) || list[0];
    setFocus(preferred);
  };

  const centerOf = (el) => {
    const r = el.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2, r };
  };

  const moveFocus = (dir) => {
    const list = focusables();
    if (!list.length) return;
    if (!focusedEl || !list.includes(focusedEl)) return setFocus(list[0]);

    const from = centerOf(focusedEl);
    const horizontal = dir === "left" || dir === "right";
    const sign = dir === "right" || dir === "down" ? 1 : -1;

    let best = null;
    let bestScore = Infinity;

    list.forEach((el) => {
      if (el === focusedEl) return;
      const to = centerOf(el);
      const dx = to.x - from.x;
      const dy = to.y - from.y;

      // 主方向必须对
      const primary = horizontal ? dx : dy;
      if (primary * sign <= 8) return;

      const secondary = horizontal ? dy : dx;
      // 同一条线上的优先，其次才看离得多远
      const score = Math.abs(primary) + Math.abs(secondary) * 2.4;
      if (score < bestScore) {
        bestScore = score;
        best = el;
      }
    });

    if (best) setFocus(best);
  };

  /* ---------- Enter / 点击动作 ---------- */

  const pulse = (el) => {
    el.classList.add("pressed");
    setTimeout(() => el.classList.remove("pressed"), 130);
  };

  const runAction = (el) => {
    if (!el) return;
    pulse(el);

    const goto = el.dataset.goto;
    if (goto) {
      setTimeout(() => open(goto), 90);
      return;
    }

    if (el.dataset.act === "wrong") {
      el.classList.remove("is-focus");
      el.classList.add("wrong");
      el.classList.remove("f");
      const stage = el.closest(".tv-screen");
      const fb = stage && stage.querySelector(".quiz-feedback");
      if (fb) {
        fb.textContent = "再想想～不着急，慢慢选";
        fb.style.color = "#FF8E86";
      }
      // 焦点留在选项里：优先下一个还没选过的，别跳到播放键上
      const row = el.parentElement;
      const options = row ? [...row.querySelectorAll(".f")] : [];
      const next = options.find((o) => o !== el && !o.classList.contains("wrong"));
      if (next) setFocus(next);
      else {
        const list = focusables();
        if (list.length) setFocus(list[0]);
      }
    }
  };

  /* ---------- 全屏试玩 ---------- */

  let openedStage = null;
  let openedHome = null;

  const open = (id) => {
    const page = pages.find((p) => p.id === id) || pages[0];
    const tv = page.frame.querySelector(".tv");
    const stage = tv.querySelector(".tv-screen");
    if (!stage) return;

    openedStage = stage;
    openedHome = tv;

    lbTv.replaceChildren(stage);
    lightbox.hidden = false;
    document.body.style.overflow = "hidden";
    lbName.textContent = `${page.title} · ${page.index + 1}/${pages.length}`;
    if (location.hash !== "#!" + page.id) {
      try { history.replaceState(null, "", "#!" + page.id); } catch (err) { /* file:// 下忽略 */ }
    }

    [...lbPills.children].forEach((b) =>
      b.classList.toggle("on", b.dataset.id === page.id)
    );

    fitLightbox();
    focusFirst();
  };

  const close = () => {
    if (!lightbox.hidden) {
      if (openedStage && openedHome) openedHome.replaceChildren(openedStage);
      openedStage = null;
      openedHome = null;
      focusedEl = null;
      lightbox.hidden = true;
      document.body.style.overflow = "";
      try { history.replaceState(null, "", location.pathname + location.search); } catch (err) { /* file:// 下忽略 */ }
      requestAnimationFrame(fitAll);
    }
  };

  /* 页面胶囊导航 */
  pages.forEach((p) => {
    const b = document.createElement("button");
    b.className = "lb-pill";
    b.dataset.id = p.id;
    b.textContent = `${p.index + 1}. ${p.title}`;
    b.addEventListener("click", (e) => {
      e.stopPropagation();
      open(p.id);
    });
    lbPills.appendChild(b);
  });

  frames.forEach((frame) => {
    frame.addEventListener("click", () => open(frame.dataset.screen));
  });

  lbClose.addEventListener("click", close);

  /* 点击画布里的按钮，等于把焦点移过去再按 OK */
  lbTv.addEventListener("click", (e) => {
    const el = e.target.closest(".f");
    if (!el) return;
    setFocus(el);
    runAction(el);
  });

  /* ---------- 遥控器 ---------- */

  window.addEventListener("keydown", (e) => {
    if (lightbox.hidden) return;

    switch (e.key) {
      case "Escape":
        e.preventDefault();
        close();
        break;
      case "ArrowLeft":
        e.preventDefault();
        moveFocus("left");
        break;
      case "ArrowRight":
        e.preventDefault();
        moveFocus("right");
        break;
      case "ArrowUp":
        e.preventDefault();
        moveFocus("up");
        break;
      case "ArrowDown":
        e.preventDefault();
        moveFocus("down");
        break;
      case "Enter":
      case " ":
        e.preventDefault();
        if (focusedEl) runAction(focusedEl);
        break;
      default:
        break;
    }
  });
  /* 允许用 #s3 直接打开某一页（方便分享/截图） */
  const initial = location.hash.replace(/^#!?/, "");
  if (initial && pages.some((p) => p.id === initial)) {
    requestAnimationFrame(() => open(initial));
  }

  window.addEventListener("hashchange", () => {
    const id = location.hash.replace(/^#!?/, "");
    if (id && pages.some((p) => p.id === id)) open(id);
    else if (!lightbox.hidden) close();
  });
})();
