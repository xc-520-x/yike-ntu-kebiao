/*
 * jw-slider.js — 教务统一身份认证滑块：在页面内部算缺口 + 真事件拖动。
 *
 * 为什么放页面里算：学校这套滑块是 longbow.slidercaptcha v2.0，
 * 拖动结束由插件自己用 safeSecure（小图 base64 末 16 字节）签名并 POST
 * /common/verifySliderCaptcha.htl，签名算法（CryptoJS AES-CBC）在页面里现成。
 * 我们在外部重算签名等于重写一遍加密，没意义 —— 只要把「拖多远」算对，
 * 剩下的交给页面自己。
 *
 * 算法（与离线 predict.py 同源，8 样本标定）：
 *   1. 小图 alpha>128 取拼图块，腐蚀 2 次取边界，再膨胀 2 次成 ~4px 环；
 *   2. 大图转灰度求 Sobel 梯度幅值（缺口边缘梯度强）；
 *   3. 边界环沿 x 滑窗，取平均梯度最大的偏移 = 缺口左缘；
 *   4. move = round(xBest * 278 / bigWidth - 3.27)，278 = 画布宽(280-2)。
 *
 * 插件自身限制：拖动量 w 必须 0 <= w <= width-40 = 240，超过直接 return false。
 */
(function () {
  var CANVAS_W = 278.0;
  var OFFSET_CANVAS = 3.27;

  var st = window.__KB_SL || (window.__KB_SL = { state: 'idle', move: -1, msg: '', best: 0 });

  function grayOf(img) {
    var W = img.naturalWidth, H = img.naturalHeight;
    var c = document.createElement('canvas');
    c.width = W; c.height = H;
    var x = c.getContext('2d');
    x.drawImage(img, 0, 0, W, H);
    var d = x.getImageData(0, 0, W, H).data;
    var g = new Float32Array(W * H);
    for (var i = 0, p = 0; i < W * H; i++, p += 4) {
      g[i] = d[p] * 0.299 + d[p + 1] * 0.587 + d[p + 2] * 0.114;
    }
    return { w: W, h: H, g: g };
  }

  function alphaOf(img) {
    var W = img.naturalWidth, H = img.naturalHeight;
    var c = document.createElement('canvas');
    c.width = W; c.height = H;
    var x = c.getContext('2d');
    x.drawImage(img, 0, 0, W, H);
    var d = x.getImageData(0, 0, W, H).data;
    var m = new Uint8Array(W * H);
    for (var i = 0, p = 3; i < W * H; i++, p += 4) m[i] = d[p] > 128 ? 1 : 0;
    return { w: W, h: H, m: m };
  }

  /* 4 邻域腐蚀/膨胀各 n 次（等价 Chebyshev 半径 n 的近似） */
  function morph(m, w, h, n, dilate) {
    var cur = m, nxt;
    for (var it = 0; it < n; it++) {
      nxt = new Uint8Array(w * h);
      for (var y = 0; y < h; y++) {
        for (var x = 0; x < w; x++) {
          var i = y * w + x, v = dilate ? 0 : 1;
          if (dilate) {
            if (cur[i] || (x > 0 && cur[i - 1]) || (x < w - 1 && cur[i + 1]) ||
                (y > 0 && cur[i - w]) || (y < h - 1 && cur[i + w])) v = 1;
          } else {
            if (!cur[i] || (x > 0 && !cur[i - 1]) || (x < w - 1 && !cur[i + 1]) ||
                (y > 0 && !cur[i - w]) || (y < h - 1 && !cur[i + w])) v = 0;
          }
          nxt[i] = v;
        }
      }
      cur = nxt;
    }
    return cur;
  }

  function solve(big, small) {
    var B = grayOf(big);
    var A = alphaOf(small);
    var W = B.w, H = B.h;

    var er = morph(A.m, A.w, A.h, 2, false);
    var bd = new Uint8Array(A.w * A.h);
    for (var i = 0; i < bd.length; i++) bd[i] = A.m[i] && !er[i] ? 1 : 0;
    var ring = morph(bd, A.w, A.h, 2, true);

    var idx = [];
    for (var y = 0; y < A.h; y++) {
      for (var x = 0; x < A.w; x++) if (ring[y * A.w + x]) idx.push(x, y);
    }
    if (idx.length < 40) return { move: -1, msg: 'ring-empty' };

    /* Sobel 幅值 */
    var gm = new Float32Array(W * H);
    var g = B.g;
    for (var yy = 1; yy < H - 1; yy++) {
      for (var xx = 1; xx < W - 1; xx++) {
        var i0 = yy * W + xx;
        var gx = g[i0 + 1] - g[i0 - 1];
        var gy = g[i0 + W] - g[i0 - W];
        gm[i0] = Math.sqrt(gx * gx + gy * gy);
      }
    }

    var best = -1, bx = 0, SW = A.w;
    for (var X = 0; X <= W - SW; X++) {
      var sum = 0, n = 0;
      for (var k = 0; k < idx.length; k += 2) {
        sum += gm[idx[k + 1] * W + X + idx[k]];
        n++;
      }
      var sc = n ? sum / n : 0;
      if (sc > best) { best = sc; bx = X; }
    }

    var mv = Math.round(bx * CANVAS_W / W - OFFSET_CANVAS);
    if (mv < 0) mv = 0;
    if (mv > 277) mv = 277;
    return { move: mv, msg: 'ok', best: Math.round(best * 100) / 100 };
  }

  function drag(move) {
    var hd = document.querySelector('#sliderDiv .slider');
    if (!hd) return 'nohandle';
    var r = hd.getBoundingClientRect();
    var sx = r.left + r.width / 2, sy = r.top + r.height / 2;
    function fire(el, type, x, y) {
      el.dispatchEvent(new MouseEvent(type, {
        bubbles: true, cancelable: true, clientX: x, clientY: y, view: window
      }));
    }
    fire(hd, 'mousedown', sx, sy);
    var n = Math.max(8, Math.ceil(move / 4)), k = 0;
    var t = setInterval(function () {
      k++;
      fire(document, 'mousemove', sx + move * k / n, sy);
      if (k >= n) {
        clearInterval(t);
        setTimeout(function () { fire(document, 'mouseup', sx + move, sy); }, 40);
      }
    }, 25);
    return 'drag ' + move;
  }

  window.__kbSliderSolve = function () {
    if (st.state === 'done') return 'done';
    if (st.state === 'running') return 'running';
    var cap = document.querySelector('#captcha-id');
    if (!cap || getComputedStyle(cap).display === 'none') { st.msg = 'nocap'; return 'nocap'; }
    var b = document.querySelector('#slider-img1'), s = document.querySelector('#slider-img2');
    if (!b || !s || !b.src || b.src.indexOf('data:') !== 0) { st.msg = 'noimg'; return 'noimg'; }
    if (!(b.complete && b.naturalWidth > 0) || !(s.complete && s.naturalWidth > 0)) {
      st.msg = 'notloaded'; return 'notloaded';
    }
    st.state = 'running';
    try {
      var r = solve(b, s);
      st.move = r.move; st.best = r.best || 0; st.msg = r.msg;
      if (r.move < 0) { st.state = 'fail'; return 'fail:' + r.msg; }
      st.msg = drag(r.move);
      st.state = 'done';
      return 'done move=' + r.move + ' best=' + st.best;
    } catch (e) {
      st.state = 'fail'; st.msg = '' + e;
      return 'err:' + e;
    }
  };
})();
