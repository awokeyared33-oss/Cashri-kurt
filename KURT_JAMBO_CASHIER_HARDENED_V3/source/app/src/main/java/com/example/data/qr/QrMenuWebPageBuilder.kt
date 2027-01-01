package com.example.data.qr

/**
 * Generates the self-contained, zero-dependency, offline-ready HTML/CSS/JS customer menu web app
 * served directly from the Cashier Android device at `GET /menu?v=1&biz=...&tid=...&qv=...&sig=...`.
 *
 * Visual design (approved Kurt & Jambo customer menu):
 * - Cream background `#FAF6F0`, Forest green `#102B16`, Gold `#E5B642` with subtle curved wave accents.
 * - Amharic (`am`) default, English (`en`) secondary with top-right language switcher pill.
 * - Chef-hat brand header, hero banner carousel, search bar & filter sheet, scrollable category chips,
 *   two-column mobile food grid, full-screen food details sheet, cart & checkout, order status tracking,
 *   and bottom navigation bar (`Home`, `Favorites`, `Cart` with red badge, `Account`).
 *
 * Offline & Security guarantees:
 * - Zero external CDNs, fonts, or internet URLs (100% inline CSS/JS/SVG for local Wi-Fi & Cashier hotspot).
 * - Menu data cached in `localStorage` scoped by `biz` for seamless offline browsing during brief drops.
 * - Zero prices, totals, or payment statuses are ever sent to `POST /api/qr/v1/orders`;
 *   only `{productId, quantity, weightKg, cookingStyle, specialNotes}`.
 * - All dynamic text rendered strictly via `textContent` (zero unsafe `innerHTML` with menu/customer data).
 * - Per-order UUID idempotency key prevents duplicate orders on shaky Wi-Fi.
 */
object QrMenuWebPageBuilder {

  fun buildHtml(
    businessName: String,
    tableName: String,
    businessNameAmharic: String = "ኩርት እና ጃምቦ",
    defaultLanguage: String = "am",
    currencySymbol: String = "ብር",
  ): String {
    val safeBizEn = escapeHtml(businessName.ifBlank { "Kurt & Jambo" })
    val safeBizAm = escapeHtml(businessNameAmharic.ifBlank { "ኩርት እና ጃምቦ" })
    val safeTable = escapeHtml(tableName.ifBlank { "Table" })
    val safeLang = if (defaultLanguage.trim().lowercase() == "en") "en" else "am"
    val safeSym = escapeHtml(currencySymbol.ifBlank { "ብር" })
    val safeBizEnJs = escapeJs(businessName.ifBlank { "Kurt & Jambo" })
    val safeBizAmJs = escapeJs(businessNameAmharic.ifBlank { "ኩርት እና ጃምቦ" })
    val safeTableJs = escapeJs(tableName.ifBlank { "Table" })
    val safeSymJs = escapeJs(currencySymbol.ifBlank { "ብር" })
    val D = "$"

    return """<!DOCTYPE html>
<html lang="$safeLang">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,viewport-fit=cover"/>
<title>$safeBizEn — $safeTable</title>
<style>
  :root{
    --cream:#FAF6F0;
    --cream-2:#F3ECE0;
    --green:#102B16;
    --green-2:#1B4423;
    --gold:#E5B642;
    --gold-dark:#C8921F;
    --gold-soft:#F7E5AE;
    --card:#FFFFFF;
    --text:#162418;
    --muted:#6A7468;
    --border:#EAE1D1;
    --danger:#D9382E;
    --ok:#1E7E4A;
    --warn:#B26F06;
    --shadow:0 4px 14px rgba(16,43,22,.07);
    --shadow-lg:0 10px 26px rgba(16,43,22,.14);
  }
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","Noto Sans Ethiopic","Droid Sans Ethiopic",Roboto,Helvetica,Arial,sans-serif}
  html,body{margin:0;padding:0;background:var(--cream);color:var(--text);min-height:100%}
  body{padding-bottom:84px;overflow-x:hidden}
  button,input,textarea{font:inherit;color:inherit}
  .hide{display:none!important}
  .app{max-width:520px;margin:0 auto;position:relative;min-height:100vh}

  /* Decorative warm gold ambient wave backdrop */
  .bg-wave{position:fixed;left:0;right:0;bottom:0;height:130px;pointer-events:none;z-index:0;opacity:.9}
  .bg-wave svg{width:100%;height:100%;display:block}

  /* Top Brand Header */
  .top-header{padding:12px 16px 8px;display:flex;align-items:center;justify-content:space-between;gap:10px;position:sticky;top:0;z-index:30;background:rgba(250,246,240,.94);backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px)}
  .brand{display:flex;align-items:center;gap:8px;min-width:0}
  .brand-logo{width:40px;height:40px;flex-shrink:0}
  .brand-text{min-width:0;line-height:1.12}
  .brand-title{font-family:Georgia,"Times New Roman",serif;font-weight:700;font-size:19px;color:var(--green);letter-spacing:-.2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
  .brand-sub{font-size:11px;font-weight:600;color:var(--gold-dark);margin-top:2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
  .lang-pill{display:inline-flex;align-items:center;gap:6px;background:var(--card);border:1px solid var(--border);border-radius:999px;padding:7px 11px;font-size:12px;font-weight:700;color:var(--green);box-shadow:0 2px 8px rgba(16,43,22,.05);cursor:pointer;min-height:40px;flex-shrink:0}
  .lang-pill:active{transform:scale(.97)}
  .flag-ico{width:18px;height:18px;border-radius:999px;overflow:hidden;flex-shrink:0;display:block;border:1px solid rgba(0,0,0,.08)}

  .content{padding:0 14px 20px;position:relative;z-index:1}

  /* Subtle context strip */
  .meta-row{display:flex;align-items:center;justify-content:space-between;gap:8px;margin:0 2px 10px}
  .table-chip{display:inline-flex;align-items:center;gap:5px;background:#EFE7D8;color:var(--green);font-size:11px;font-weight:700;padding:4px 10px;border-radius:999px}
  .offline-pill{display:inline-flex;align-items:center;gap:5px;background:#FDF0D5;color:#8E5700;font-size:11px;font-weight:700;padding:4px 10px;border-radius:999px}
  .notice{margin:0 0 10px;padding:10px 12px;border-radius:14px;font-size:13px;font-weight:600;border:1px solid var(--border);background:var(--card);box-shadow:var(--shadow)}
  .notice.ok{background:#E7F5EC;border-color:#BCE0C8;color:var(--ok)}
  .notice.err{background:#FDECEC;border-color:#F2C4C1;color:var(--danger)}
  .notice.warn{background:#FDF3DE;border-color:#F2D8A3;color:#8E5700}

  /* Hero Banner Carousel */
  .hero-wrap{position:relative;margin-bottom:14px;border-radius:20px;overflow:hidden;box-shadow:var(--shadow-lg);background:linear-gradient(125deg,#0B1F10 0%,#16381D 58%,#2C220B 100%);min-height:158px}
  .hero-slide{display:flex;align-items:center;justify-content:space-between;min-height:158px;position:relative;padding:18px 16px 24px;color:#fff}
  .hero-bg-img{position:absolute;right:0;top:0;bottom:0;width:58%;object-fit:cover;opacity:.92;-webkit-mask-image:linear-gradient(to left,rgba(0,0,0,1) 52%,rgba(0,0,0,0) 100%);mask-image:linear-gradient(to left,rgba(0,0,0,1) 52%,rgba(0,0,0,0) 100%);pointer-events:none}
  .hero-copy{position:relative;z-index:2;max-width:64%}
  .hero-title{font-size:21px;font-weight:800;line-height:1.18;margin:0;color:#FAF6F0;text-shadow:0 2px 6px rgba(0,0,0,.35)}
  .hero-title-accent{color:var(--gold);display:block}
  .hero-sub{font-size:12px;line-height:1.35;margin:6px 0 12px;color:rgba(250,246,240,.9);text-shadow:0 1px 4px rgba(0,0,0,.35)}
  .hero-cta{display:inline-flex;align-items:center;gap:6px;background:var(--gold);color:var(--green);border:0;border-radius:999px;padding:9px 15px;font-size:12px;font-weight:800;cursor:pointer;box-shadow:0 4px 10px rgba(0,0,0,.22);min-height:38px}
  .hero-cta:active{transform:scale(.97)}
  .hero-dots{position:absolute;left:0;right:0;bottom:9px;display:flex;justify-content:center;gap:6px;z-index:3}
  .hero-dot{width:7px;height:7px;border-radius:999px;border:0;padding:0;background:rgba(255,255,255,.45);cursor:pointer;transition:width .2s}
  .hero-dot.active{width:18px;background:var(--gold)}

  /* Search Row */
  .search-row{display:flex;align-items:center;gap:8px;margin-bottom:12px}
  .search-box{flex:1;display:flex;align-items:center;gap:8px;background:var(--card);border:1px solid var(--border);border-radius:999px;padding:0 14px;min-height:46px;box-shadow:var(--shadow)}
  .search-box input{flex:1;border:0;outline:0;background:transparent;font-size:14px;min-width:0}
  .search-box input::placeholder{color:#8B9289}
  .filter-btn{width:46px;height:46px;border-radius:999px;border:1px solid var(--border);background:var(--card);display:inline-flex;align-items:center;justify-content:center;cursor:pointer;box-shadow:var(--shadow);color:var(--green);flex-shrink:0}
  .filter-btn.active{background:var(--green);color:#fff;border-color:var(--green)}
  .filter-panel{background:var(--card);border:1px solid var(--border);border-radius:16px;padding:10px;margin:-4px 0 12px;display:flex;flex-wrap:wrap;gap:8px;box-shadow:var(--shadow)}
  .chip-toggle{border:1px solid var(--border);background:var(--cream);color:var(--green);border-radius:999px;padding:7px 12px;font-size:12px;font-weight:700;cursor:pointer;min-height:36px}
  .chip-toggle.active{background:var(--green);color:#fff;border-color:var(--green)}

  /* Category Chips */
  .cats{display:flex;gap:8px;overflow-x:auto;padding:2px 2px 10px;scrollbar-width:none;-ms-overflow-style:none}
  .cats::-webkit-scrollbar{display:none}
  .cat{white-space:nowrap;border:1px solid var(--border);background:var(--card);color:var(--green);border-radius:999px;padding:9px 15px;font-size:13px;font-weight:700;cursor:pointer;min-height:40px;box-shadow:0 2px 6px rgba(16,43,22,.04);flex-shrink:0;display:inline-flex;align-items:center;gap:5px}
  .cat.active{background:var(--green);color:#fff;border-color:var(--green);box-shadow:0 4px 10px rgba(16,43,22,.2)}

  /* 2-Column Mobile Food Grid */
  .food-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;margin-top:4px}
  .food-card{background:var(--card);border:1px solid var(--border);border-radius:18px;padding:8px;box-shadow:var(--shadow);display:flex;flex-direction:column;position:relative;cursor:pointer;transition:transform .12s}
  .food-card:active{transform:scale(.985)}
  .food-media{position:relative;width:100%;aspect-ratio:4/3;border-radius:13px;overflow:hidden;background:linear-gradient(135deg,#F3E9D6,#E7D5B0);display:flex;align-items:center;justify-content:center}
  .food-media img{width:100%;height:100%;object-fit:cover;display:block}
  .food-placeholder{display:flex;flex-direction:column;align-items:center;justify-content:center;color:var(--green);opacity:.82}
  .food-placeholder span{font-size:32px;line-height:1}
  .food-badge{position:absolute;top:7px;left:7px;background:var(--gold);color:var(--green);font-size:10px;font-weight:800;padding:3px 7px;border-radius:999px;max-width:65%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  .fav-btn{position:absolute;top:6px;right:6px;width:32px;height:32px;border-radius:999px;border:0;background:rgba(255,255,255,.92);display:inline-flex;align-items:center;justify-content:center;cursor:pointer;box-shadow:0 2px 6px rgba(0,0,0,.12);color:var(--green)}
  .fav-btn.active{color:var(--danger)}
  .food-info{padding:8px 3px 2px;display:flex;flex-direction:column;flex:1;justify-content:space-between}
  .food-name{font-size:13.5px;font-weight:800;color:var(--green);line-height:1.25;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;min-height:34px}
  .stars-row{display:flex;align-items:center;gap:4px;margin-top:3px;font-size:11px;font-weight:700;color:var(--muted)}
  .stars{color:var(--gold-dark);letter-spacing:-.5px;font-size:11.5px}
  .food-foot{display:flex;align-items:center;justify-content:space-between;gap:6px;margin-top:6px}
  .food-price{font-size:14.5px;font-weight:800;color:var(--green);white-space:nowrap}
  .add-circle{width:36px;height:36px;border-radius:999px;border:0;background:var(--green);color:#fff;font-size:21px;font-weight:600;line-height:1;display:inline-flex;align-items:center;justify-content:center;cursor:pointer;flex-shrink:0;box-shadow:0 3px 8px rgba(16,43,22,.22);position:relative}
  .add-circle:active{transform:scale(.94)}
  .add-circle .mini-qty{position:absolute;top:-5px;right:-5px;min-width:18px;height:18px;padding:0 4px;border-radius:999px;background:var(--gold);color:var(--green);font-size:10px;font-weight:800;display:flex;align-items:center;justify-content:center;border:1.5px solid #fff}
  .oos-pill{background:#FDECEC;color:var(--danger);font-size:10px;font-weight:800;padding:5px 8px;border-radius:999px;white-space:nowrap}

  /* Empty State */
  .empty-card{background:var(--card);border:1px solid var(--border);border-radius:18px;padding:24px 16px;text-align:center;color:var(--muted);box-shadow:var(--shadow);grid-column:1/-1}
  .empty-card h3{margin:8px 0 4px;color:var(--green);font-size:16px}
  .empty-card p{margin:0;font-size:13px}

  /* Section panels (Cart, Account, Active Orders) */
  .panel{background:var(--card);border:1px solid var(--border);border-radius:20px;padding:15px;margin-bottom:12px;box-shadow:var(--shadow)}
  .panel h2{margin:0 0 8px;font-size:17px;font-weight:800;color:var(--green)}
  .muted{color:var(--muted);font-size:12.5px}
  .field{width:100%;border:1px solid var(--border);border-radius:12px;padding:11px 13px;background:var(--cream);margin-top:6px;font-size:14px;outline:0}
  .field:focus{border-color:var(--green);background:#fff}
  .btn-primary{width:100%;border:0;border-radius:999px;background:var(--green);color:#fff;font-size:15px;font-weight:800;padding:13px 18px;cursor:pointer;min-height:48px;display:inline-flex;align-items:center;justify-content:center;gap:8px;box-shadow:0 5px 14px rgba(16,43,22,.2)}
  .btn-primary:disabled{opacity:.48;cursor:not-allowed}
  .btn-gold{width:100%;border:0;border-radius:999px;background:var(--gold);color:var(--green);font-size:15px;font-weight:800;padding:12px 18px;cursor:pointer;min-height:46px;display:inline-flex;align-items:center;justify-content:center;gap:8px}
  .btn-outline{width:100%;border:1px solid var(--border);border-radius:999px;background:#fff;color:var(--green);font-size:14px;font-weight:700;padding:11px 16px;cursor:pointer;min-height:44px}

  /* Cart Item */
  .cart-item{display:flex;gap:10px;align-items:flex-start;padding:10px 0;border-bottom:1px solid var(--border)}
  .cart-item:last-child{border-bottom:0;padding-bottom:0}
  .cart-thumb{width:64px;height:64px;border-radius:12px;object-fit:cover;background:var(--cream-2);flex-shrink:0;display:flex;align-items:center;justify-content:center;overflow:hidden}
  .cart-thumb img{width:100%;height:100%;object-fit:cover}
  .cart-body{flex:1;min-width:0}
  .cart-title{font-weight:800;color:var(--green);font-size:14px}
  .cart-controls{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-top:8px}
  .stepper-sm{display:inline-flex;align-items:center;gap:8px;background:var(--cream);border:1px solid var(--border);border-radius:999px;padding:3px 6px}
  .stepper-sm button{width:30px;height:30px;border-radius:999px;border:0;background:#fff;color:var(--green);font-weight:800;font-size:17px;cursor:pointer;display:inline-flex;align-items:center;justify-content:center}
  .stepper-sm span{min-width:20px;text-align:center;font-weight:800;font-size:14px}
  .remove-btn{border:0;background:#FDECEC;color:var(--danger);border-radius:999px;padding:6px 10px;font-size:11px;font-weight:800;cursor:pointer;min-height:32px}
  .summary-line{display:flex;justify-content:space-between;font-size:14px;padding:4px 0}
  .summary-total{font-size:18px;font-weight:800;color:var(--green);border-top:1px dashed var(--border);margin-top:6px;padding-top:8px}

  /* Status Badge */
  .status-pill{display:inline-block;padding:4px 10px;border-radius:999px;font-size:11px;font-weight:800}
  .st-pending{background:#FDF3DE;color:var(--warn)}
  .st-ok{background:#E5F5EB;color:var(--ok)}
  .st-err{background:#FDECEC;color:var(--danger)}

  /* Full-screen Food Detail Sheet (matching right mockup) */
  .detail-overlay{position:fixed;inset:0;z-index:80;background:var(--cream);overflow-y:auto;-webkit-overflow-scrolling:touch}
  .detail-shell{max-width:520px;margin:0 auto;min-height:100vh;position:relative;display:flex;flex-direction:column;background:var(--cream)}
  .detail-hero{position:relative;width:100%;height:300px;background:linear-gradient(145deg,#133219,#2D2209);overflow:hidden;flex-shrink:0}
  .detail-hero img{width:100%;height:100%;object-fit:cover;display:block}
  .detail-hero-ph{width:100%;height:100%;display:flex;align-items:center;justify-content:center;font-size:74px;color:var(--gold)}
  .detail-top-actions{position:absolute;top:14px;left:14px;right:14px;display:flex;justify-content:space-between;align-items:center;z-index:5}
  .circle-overlay{width:44px;height:44px;border-radius:999px;border:0;background:rgba(16,43,22,.68);color:#fff;display:inline-flex;align-items:center;justify-content:center;cursor:pointer;box-shadow:0 4px 12px rgba(0,0,0,.22)}
  .circle-overlay.light{background:rgba(255,255,255,.94);color:var(--green)}
  .circle-overlay.light.active{color:var(--danger)}
  .detail-sheet{position:relative;margin-top:-42px;background:var(--cream);border-radius:30px 30px 0 0;padding:22px 18px 28px;flex:1;z-index:4;box-shadow:0 -8px 24px rgba(16,43,22,.16)}
  .detail-swoop{position:absolute;top:-1px;right:0;width:170px;height:28px;pointer-events:none}
  .detail-title{font-size:24px;font-weight:800;color:var(--green);margin:0 0 6px;line-height:1.18}
  .detail-desc{font-size:14px;line-height:1.5;color:#2E3B30;margin:8px 0 14px}
  .gold-price-pill{display:inline-block;background:linear-gradient(135deg,#F0C95A,#E5B642);color:var(--green);font-size:20px;font-weight:900;padding:8px 18px;border-radius:14px;box-shadow:0 4px 12px rgba(200,146,31,.25)}
  .detail-meta-chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:10px}
  .detail-chip{background:#EFE7D8;color:var(--green);font-size:11.5px;font-weight:700;padding:5px 10px;border-radius:999px}
  .detail-stepper{display:inline-flex;align-items:center;gap:18px;background:var(--card);border:1px solid var(--border);border-radius:999px;padding:6px 14px;margin:14px 0;box-shadow:var(--shadow)}
  .detail-stepper button{width:36px;height:36px;border-radius:999px;border:0;background:var(--cream);color:var(--green);font-size:22px;font-weight:800;cursor:pointer;display:inline-flex;align-items:center;justify-content:center}
  .detail-stepper span{font-size:18px;font-weight:800;min-width:28px;text-align:center;color:var(--green)}
  .ing-title{font-size:14px;font-weight:800;color:var(--green);margin:16px 0 10px}
  .ing-row{display:flex;gap:10px;overflow-x:auto;padding-bottom:6px;scrollbar-width:none}
  .ing-row::-webkit-scrollbar{display:none}
  .ing-chip{flex-shrink:0;width:68px;text-align:center}
  .ing-circle{width:56px;height:56px;margin:0 auto 5px;border-radius:999px;background:#fff;border:1px solid var(--border);display:flex;align-items:center;justify-content:center;font-size:19px;font-weight:800;color:var(--green);box-shadow:0 3px 8px rgba(16,43,22,.08)}
  .ing-label{font-size:11px;font-weight:600;color:#2E3B30;line-height:1.2;word-break:break-word}
  .detail-bottom-wave{margin:16px -18px -28px;padding:18px 18px 26px;background:linear-gradient(180deg,rgba(250,246,240,0) 0%,rgba(229,182,66,.22) 100%);position:relative}

  /* Bottom Navigation Bar */
  .bottom-nav{position:fixed;bottom:0;left:0;right:0;z-index:50;background:rgba(255,255,255,.97);border-top:1px solid var(--border);box-shadow:0 -4px 18px rgba(16,43,22,.08);padding:6px 6px calc(6px + env(safe-area-inset-bottom,0px))}
  .bottom-nav-inner{max-width:520px;margin:0 auto;display:grid;grid-template-columns:repeat(4,1fr);gap:2px}
  .nav-btn{border:0;background:transparent;color:var(--muted);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;padding:6px 4px;border-radius:12px;cursor:pointer;min-height:48px;font-size:11px;font-weight:700;position:relative}
  .nav-btn.active{color:var(--green);background:rgba(229,182,66,.16)}
  .nav-badge{position:absolute;top:2px;left:50%;margin-left:4px;min-width:19px;height:19px;padding:0 5px;border-radius:999px;background:var(--danger);color:#fff;font-size:10px;font-weight:800;display:flex;align-items:center;justify-content:center;border:2px solid #fff}
</style>
</head>
<body>
<div class="bg-wave" aria-hidden="true">
  <svg viewBox="0 0 400 120" preserveAspectRatio="none">
    <path d="M0,78 C110,122 250,26 400,66 L400,120 L0,120 Z" fill="#E5B642" opacity="0.22"/>
    <path d="M0,96 C140,62 280,126 400,82 L400,120 L0,120 Z" fill="#C8921F" opacity="0.22"/>
  </svg>
</div>

<div class="app">
  <header class="top-header">
    <div class="brand">
      <svg id="brandLogoSvg" class="brand-logo" viewBox="0 0 48 48" fill="none" aria-hidden="true">
        <path d="M13 24c-4.5 0-8-3.4-8-7.7 0-3.7 2.6-6.7 6.1-7.5C12.7 5.3 16.4 3 20.6 3c2.4 0 4.6.8 6.4 2.1C28.8 3.8 31 3 33.4 3c4.2 0 7.9 2.3 9.5 5.8C46.4 9.6 49 12.6 49 16.3" stroke="#E5B642" stroke-width="0"/>
        <path d="M14 25c-4 0-7-3.1-7-7s3-7 7-7c.7 0 1.4.1 2 .3C17.4 7.7 20.5 5 24 5s6.6 2.7 8 6.3c.6-.2 1.3-.3 2-.3 4 0 7 3.1 7 7s-3 7-7 7v11c0 1.7-1.3 3-3 3H17c-1.7 0-3-1.3-3-3V25Z" fill="#FAF6F0" stroke="#C8921F" stroke-width="2.6" stroke-linejoin="round"/>
        <path d="M14 33h20" stroke="#E5B642" stroke-width="2.4" stroke-linecap="round"/>
        <path d="M20 26v7M24 25v8M28 26v7" stroke="#C8921F" stroke-width="1.8" stroke-linecap="round" opacity=".7"/>
      </svg>
      <img id="brandLogoImg" class="brand-logo hide" style="border-radius:10px;object-fit:cover;border:1px solid #EAE1D1" alt=""/>
      <div class="brand-text">
        <div class="brand-title" id="brandTitle">$safeBizEn</div>
        <div class="brand-sub" id="brandSub">ምግብ ቤት እና ካፌ</div>
      </div>
    </div>
    <button class="lang-pill" id="langBtn" type="button" aria-label="Switch language">
      <svg class="flag-ico" viewBox="0 0 24 24" aria-hidden="true" id="langFlag">
        <rect width="24" height="8" y="0" fill="#078930"/>
        <rect width="24" height="8" y="8" fill="#FCDD09"/>
        <rect width="24" height="8" y="16" fill="#DA121A"/>
        <circle cx="12" cy="12" r="4.3" fill="#0F47AF"/>
        <circle cx="12" cy="12" r="2" fill="none" stroke="#FCDD09" stroke-width="1"/>
      </svg>
      <span id="langLabel">አማርኛ</span>
      <span aria-hidden="true" style="font-size:10px;opacity:.75">▾</span>
    </button>
  </header>

  <main class="content">
    <div class="meta-row">
      <span class="table-chip" id="tableBadge">$safeTable</span>
      <span class="offline-pill hide" id="offlinePill"></span>
    </div>
    <div id="noticeBar" class="notice hide"></div>

    <!-- HOME VIEW -->
    <section id="viewHome">
      <div class="hero-wrap" id="heroCarousel">
        <div id="heroSlide"></div>
        <div class="hero-dots" id="heroDots"></div>
      </div>

      <div class="search-row">
        <label class="search-box" aria-label="Search menu">
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="#102B16" stroke-width="2.2" stroke-linecap="round"><circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/></svg>
          <input id="searchInput" type="search" maxlength="80" placeholder="ምግብ ይፈልጉ..."/>
        </label>
        <button class="filter-btn" id="filterBtn" type="button" aria-label="Filter menu">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M4 6h16M4 12h16M4 18h16"/><circle cx="9" cy="6" r="2" fill="currentColor"/><circle cx="15" cy="12" r="2" fill="currentColor"/><circle cx="11" cy="18" r="2" fill="currentColor"/></svg>
        </button>
      </div>
      <div id="filterPanel" class="filter-panel hide">
        <button type="button" class="chip-toggle" id="fltInStock"></button>
        <button type="button" class="chip-toggle" id="fltFeatured"></button>
        <button type="button" class="chip-toggle" id="fltReset"></button>
      </div>

      <div class="cats" id="catRow"></div>
      <div class="food-grid" id="foodGrid"></div>
    </section>

    <!-- FAVORITES VIEW -->
    <section id="viewFav" class="hide">
      <div class="panel">
        <h2 id="favTitle">የምወዳቸው ምግቦች</h2>
        <div class="muted" id="favSub">በፍጥነት ለማዘዝ የሚወዷቸውን ምግቦች ያስቀምጡ።</div>
      </div>
      <div class="food-grid" id="favGrid"></div>
    </section>

    <!-- CART VIEW -->
    <section id="viewCart" class="hide">
      <div class="panel">
        <h2 id="cartTitle">የእርስዎ ጋሪ</h2>
        <div id="cartItems"></div>
      </div>
      <div class="panel hide" id="cartCheckoutPanel">
        <label class="muted" for="orderNotes" id="notesLbl">ለማእድ ቤት ልዩ መመሪያ</label>
        <textarea id="orderNotes" class="field" rows="2" maxlength="200"></textarea>
        <div style="height:8px"></div>
        <label class="muted" for="cartCustName" id="custNameLbl">ስምዎ (አማራጭ)</label>
        <input id="cartCustName" class="field" type="text" maxlength="60"/>
        <div style="height:8px"></div>
        <label class="muted" for="cartCustPhone" id="custPhoneLbl">ስልክ ቁጥር (አማራጭ)</label>
        <input id="cartCustPhone" class="field" type="tel" maxlength="20"/>
        <div style="height:12px"></div>
        <div id="cartSummary"></div>
        <div class="muted" id="cashierConfirmHint" style="margin:8px 0 12px"></div>
        <button class="btn-primary" id="placeOrderBtn" type="button"></button>
      </div>
    </section>

    <!-- ACCOUNT / TABLE / ORDER STATUS VIEW -->
    <section id="viewAccount" class="hide">
      <div class="panel hide" id="orderStatusPanel"></div>
      <div class="panel">
        <h2 id="acctTitle">የጠረጴዛ መረጃ</h2>
        <div class="muted" id="acctSub"></div>
        <div style="height:8px"></div>
        <label class="muted" for="acctName" id="acctNameLbl"></label>
        <input id="acctName" class="field" type="text" maxlength="60"/>
        <div style="height:8px"></div>
        <label class="muted" for="acctPhone" id="acctPhoneLbl"></label>
        <input id="acctPhone" class="field" type="tel" maxlength="20"/>
        <div style="height:12px"></div>
        <button class="btn-primary" id="saveAcctBtn" type="button"></button>
        <div style="height:8px"></div>
        <button class="btn-outline" id="refreshMenuBtn" type="button"></button>
      </div>
      <div class="panel hide" id="restaurantInfoPanel"></div>
    </section>
  </main>
</div>

<!-- FULL-SCREEN FOOD DETAIL SHEET -->
<div class="detail-overlay hide" id="detailOverlay" role="dialog" aria-modal="true">
  <div class="detail-shell">
    <div class="detail-hero" id="detailHero">
      <div class="detail-top-actions">
        <button class="circle-overlay" id="detailBackBtn" type="button" aria-label="Back">
          <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"><path d="m15 18-6-6 6-6"/></svg>
        </button>
        <button class="circle-overlay light" id="detailFavBtn" type="button" aria-label="Favorite"></button>
      </div>
      <div id="detailMedia" style="width:100%;height:100%"></div>
    </div>
    <div class="detail-sheet">
      <svg class="detail-swoop" viewBox="0 0 180 30" fill="none" aria-hidden="true">
        <path d="M0 2 C70 28 130 22 180 0" stroke="#E5B642" stroke-width="4" stroke-linecap="round"/>
      </svg>
      <h2 class="detail-title" id="detailTitle"></h2>
      <div id="detailRating" class="stars-row hide"></div>
      <p class="detail-desc" id="detailDesc"></p>
      <div id="detailPrice" class="gold-price-pill"></div>
      <div id="detailMetaChips" class="detail-meta-chips hide"></div>

      <div>
        <div class="detail-stepper">
          <button type="button" id="detailMinus" aria-label="Decrease">−</button>
          <span id="detailQty">1</span>
          <button type="button" id="detailPlus" aria-label="Increase">+</button>
        </div>
      </div>

      <button type="button" class="btn-primary" id="detailAddBtn"></button>

      <div id="detailIngWrap" class="hide">
        <div class="ing-title" id="detailIngTitle"></div>
        <div class="ing-row" id="detailIngRow"></div>
      </div>

      <div style="margin-top:12px">
        <label class="muted" for="detailNote" id="detailNoteLbl"></label>
        <input id="detailNote" class="field" type="text" maxlength="120"/>
      </div>

      <div class="detail-bottom-wave">
        <button type="button" class="btn-primary" id="detailOrderNowBtn"></button>
      </div>
    </div>
  </div>
</div>

<!-- BOTTOM NAVIGATION BAR -->
<nav class="bottom-nav" aria-label="Main navigation">
  <div class="bottom-nav-inner">
    <button type="button" class="nav-btn active" data-tab="home" id="navHome">
      <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M12 3 3 10.2V21h6v-6h6v6h6V10.2L12 3Z"/></svg>
      <span id="lblNavHome">ቤት</span>
    </button>
    <button type="button" class="nav-btn" data-tab="fav" id="navFav">
      <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M12 21.35 10.55 20C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09A5.99 5.99 0 0 1 16.5 3C19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35Z"/></svg>
      <span id="lblNavFav">የምወደው</span>
    </button>
    <button type="button" class="nav-btn" data-tab="cart" id="navCart">
      <span class="nav-badge" id="navCartBadge">0</span>
      <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"><circle cx="9" cy="20" r="1.5" fill="currentColor"/><circle cx="18" cy="20" r="1.5" fill="currentColor"/><path d="M2 3h3l2.6 11.5A2 2 0 0 0 9.6 16h8.2a2 2 0 0 0 1.9-1.5L21 7H6"/></svg>
      <span id="lblNavCart">ጋሪ</span>
    </button>
    <button type="button" class="nav-btn" data-tab="account" id="navAccount">
      <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M12 12a4.5 4.5 0 1 0 0-9 4.5 4.5 0 0 0 0 9Zm0 2c-4.4 0-8 2.2-8 5v2h16v-2c0-2.8-3.6-5-8-5Z"/></svg>
      <span id="lblNavAccount">መለያ</span>
    </button>
  </div>
</nav>

<script>
(function(){
  const qs = new URLSearchParams(window.location.search);
  const biz = qs.get('biz') || '';
  const tid = qs.get('tid') || '';
  const qv = Number(qs.get('qv') || '0');
  const sig = qs.get('sig') || '';
  const ver = qs.get('v') || '1';

  const sessKey = 'kj_sess_' + biz;
  const orderKey = 'kj_last_order_' + biz + '_' + tid;
  const langKey = 'kj_lang_' + biz;
  const favKey = 'kj_favs_' + biz;
  const menuCacheKey = 'kj_menu_cache_' + biz;
  const cartKey = 'kj_cart_' + biz + '_' + tid;

  const I18N = {
    am: {
      sub: 'ምግብ ቤት እና ካፌ',
      langName: 'አማርኛ',
      tablePrefix: 'ጠረጴዛ',
      offlineBadge: 'ከመስመር ውጭ • የተቀመጠ ምናሌ',
      heroWelcome1: 'እንኳን ደህና',
      heroWelcome2: 'መጣችሁ!',
      heroSub: 'ጥሩ ምግብ፣ ጥሩ አከባቢ!',
      heroCta: 'ምናሌ ይጀምሩ',
      searchPh: 'ምግብ ይፈልጉ...',
      fltInStock: 'ያለ ብቻ',
      fltFeatured: 'ተመራጭ ምግቦች',
      fltReset: 'ሁሉንም አሳይ',
      allCat: 'ሁሉም',
      navHome: 'ቤት',
      navFav: 'የምወደው',
      navCart: 'ጋሪ',
      navAccount: 'መለያ',
      outOfStock: 'አልቋል',
      emptyTitle: 'ምግብ አልተገኘም',
      emptySub: 'ሌላ ፍለጋ ወይም ምድብ ይሞክሩ።',
      favTitle: 'የምወዳቸው ምግቦች',
      favSub: 'በፍጥነት ለማዘዝ የሚወዷቸውን ምግቦች እዚህ ያገኛሉ።',
      favEmpty: 'ገና ምንም የምትወዱት ምግብ አልተመረጠም።',
      cartTitle: 'የእርስዎ ጋሪ',
      cartEmpty: 'ጋሪዎ ባዶ ነው። ከምናሌ ምግቦችን ይምረጡ።',
      notesLbl: 'ለማእድ ቤት ልዩ መመሪያ',
      notesPh: 'በረዶ ትንሽ፣ ቅመም ብዙ፣ አለርጂ...',
      custNameLbl: 'ስምዎ (አማራጭ)',
      custPhoneLbl: 'ስልክ ቁጥር (አማራጭ)',
      estSubtotal: 'ግምታዊ ጠቅላላ',
      cashierConfirm: 'የመጨረሻው ዋጋና ክፍያ በካሸር ይረጋገጣል።',
      placeOrder: 'ትዕዛዝ ላክ',
      sending: 'በመላክ ላይ...',
      remove: 'አስወግድ',
      addToCart: 'ወደ ጋሪ ይጨምሩ',
      addedToast: 'ወደ ጋሪ ተጨምሯል',
      orderNow: 'አሁን ይዘዙ',
      ingredients: 'የሚያስፈልጉ ንጥረ ነገሮች',
      itemNoteLbl: 'የማብሰል ምርጫ / ማስታወሻ',
      itemNotePh: 'መካከለኛ የተጠበሰ፣ ተጨማሪ ሚጥሚጣ...',
      prepMin: 'ደቂቃ',
      allergens: 'አለርጂ',
      serving: 'መጠን',
      popular: 'ተወዳጅ',
      prepNote: 'ዝግጅት',
      infoTitle: 'የምግብ ቤቱ መረጃ',
      acctTitle: 'የጠረጴዛ መረጃ',
      acctSub: 'ስምዎንና ስልክዎን ካስገቡ ቀጣይ ትዕዛዞችዎን በቀላሉ እናስታውሳለን።',
      saveAcct: 'መረጃ አስቀምጥ',
      refreshMenu: 'ምናሌ አድስ',
      acctSaved: 'መረጃዎ ተቀምጧል።',
      welcomeBack: 'እንኳን በደህና ተመለሱ፣ ',
      prevOrders: ' • የቀድሞ ትዕዛዞች: ',
      orderReceived: 'ትዕዛዝዎ ደርሷል! ቁጥር: ',
      orderRef: 'ትዕዛዝ',
      paymentLbl: 'ክፍያ: ',
      paymentNote: ' (በካሸር ወይም በአስተናጋጅ ይከፈላል)',
      connectErr: 'ከምግብ ቤቱ ሰርቨር ጋር መገናኘት አልተቻለም።',
      orderOfflineErr: 'ትዕዛዝ ለመላክ ከምግብ ቤቱ Wi-Fi ጋር ይገናኙ።'
    },
    en: {
      sub: 'Restaurant & Cafe',
      langName: 'English',
      tablePrefix: 'Table',
      offlineBadge: 'Offline • Cached Menu',
      heroWelcome1: 'Welcome to',
      heroWelcome2: 'Our Table!',
      heroSub: 'Fresh food, warm atmosphere!',
      heroCta: 'Explore Menu',
      searchPh: 'Search dishes...',
      fltInStock: 'In stock only',
      fltFeatured: 'Featured',
      fltReset: 'Reset filters',
      allCat: 'All',
      navHome: 'Home',
      navFav: 'Favorites',
      navCart: 'Cart',
      navAccount: 'Account',
      outOfStock: 'Out of stock',
      emptyTitle: 'No dishes found',
      emptySub: 'Try another search term or category.',
      favTitle: 'Your Favorites',
      favSub: 'Quickly reorder dishes you love.',
      favEmpty: 'Tap the heart on any dish to save it here.',
      cartTitle: 'Your Cart',
      cartEmpty: 'Your cart is empty. Pick dishes from the menu.',
      notesLbl: 'Special instructions for kitchen',
      notesPh: 'Less ice, extra spicy, allergies...',
      custNameLbl: 'Your name (optional)',
      custPhoneLbl: 'Phone number (optional)',
      estSubtotal: 'Estimated Total',
      cashierConfirm: 'Final price and payment are confirmed by the Cashier.',
      placeOrder: 'Place Order',
      sending: 'Sending...',
      remove: 'Remove',
      addToCart: 'Add to Cart',
      addedToast: 'Added to cart',
      orderNow: 'Order Now',
      ingredients: 'Ingredients',
      itemNoteLbl: 'Cooking preference / note',
      itemNotePh: 'Medium well, extra mitmita...',
      prepMin: 'min',
      allergens: 'Allergens',
      serving: 'Serving',
      popular: 'Popular',
      prepNote: 'Prep',
      infoTitle: 'Restaurant Info',
      acctTitle: 'Table & Guest Profile',
      acctSub: 'Save your name or phone so we recognize your next visit.',
      saveAcct: 'Save Profile',
      refreshMenu: 'Refresh Menu',
      acctSaved: 'Profile saved.',
      welcomeBack: 'Welcome back, ',
      prevOrders: ' • Previous orders: ',
      orderReceived: 'Order received! Ref: ',
      orderRef: 'Order',
      paymentLbl: 'Payment: ',
      paymentNote: ' (settle with Cashier or Waiter)',
      connectErr: 'Cannot connect to the restaurant server.',
      orderOfflineErr: 'Connect to restaurant Wi-Fi to submit your order.'
    }
  };

  let lang = localStorage.getItem(langKey) || '$safeLang';
  if (lang !== 'am' && lang !== 'en') lang = 'am';
  let bizNameEn = '$safeBizEnJs';
  let bizNameAm = '$safeBizAmJs';
  let tableName = '$safeTableJs';
  let currencySymbol = '$safeSymJs';
  let currencyCode = 'ETB';
  let sessionToken = localStorage.getItem(sessKey) || '';
  let activeOrderId = localStorage.getItem(orderKey) || '';
  let favorites = loadJson(favKey, []);
  if (!Array.isArray(favorites)) favorites = [];
  let cart = loadJson(cartKey, {});
  if (!cart || typeof cart !== 'object') cart = {};

  let menuConfig = null;
  let categories = [];
  let banners = [];
  let menuItems = [];
  let activeTab = 'home';
  let activeCat = 'ALL';
  let searchQuery = '';
  let filterInStock = false;
  let filterFeatured = false;
  let heroIndex = 0;
  let heroTimer = null;
  let pollTimer = null;
  let pendingIdempKey = '';
  let detailItem = null;
  let detailQty = 1;
  let isOfflineMode = false;

  const $D = (id) => document.getElementById(id);
  const tr = () => I18N[lang] || I18N.am;

  function loadJson(key, fallback){
    try {
      const raw = localStorage.getItem(key);
      return raw ? JSON.parse(raw) : fallback;
    } catch (_) { return fallback; }
  }
  function saveJson(key, val){
    try { localStorage.setItem(key, JSON.stringify(val)); } catch (_) {}
  }

  function makeUuid(){
    if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
    return 'ord-' + Date.now() + '-' + Math.random().toString(16).slice(2) + '-' + Math.random().toString(16).slice(2);
  }

  function safeLocalAssetUrl(url){
    if (!url || typeof url !== 'string') return null;
    const trimmed = url.trim();
    return trimmed.startsWith('/api/qr/v1/menu/') ? trimmed : null;
  }

  function formatMoney(val, codeOverride){
    const n = Number(val || 0);
    const numStr = Number.isInteger(Math.round(n * 100) / 100) && Math.abs(n - Math.round(n)) < 0.005
      ? String(Math.round(n))
      : n.toFixed(2);
    const code = (codeOverride && String(codeOverride).trim()) ? String(codeOverride).trim() : (currencyCode || 'ETB');
    if (lang === 'am') {
      const sym = (code === 'ETB') ? 'ብር' : (currencySymbol || code);
      return sym + ' ' + numStr;
    }
    return numStr + ' ' + code;
  }

  function itemName(item){
    return lang === 'am' ? (item.nameAmharic || item.nameEnglish || '') : (item.nameEnglish || item.nameAmharic || '');
  }
  function itemDesc(item){
    return lang === 'am' ? (item.descriptionAmharic || item.descriptionEnglish || '') : (item.descriptionEnglish || item.descriptionAmharic || '');
  }
  function catName(cat){
    return lang === 'am' ? (cat.nameAmharic || cat.nameEnglish || '') : (cat.nameEnglish || cat.nameAmharic || '');
  }

  function showNotice(text, kind){
    const el = $D('noticeBar');
    if (!text) { el.className = 'notice hide'; el.textContent = ''; return; }
    el.textContent = text;
    el.className = 'notice ' + (kind || 'ok');
  }

  function heartSvg(filled){
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('width', '18'); svg.setAttribute('height', '18');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('fill', filled ? 'currentColor' : 'none');
    svg.setAttribute('stroke', 'currentColor'); svg.setAttribute('stroke-width', '2.2');
    const p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    p.setAttribute('d', 'M12 21.35 10.55 20C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09A5.99 5.99 0 0 1 16.5 3C19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35Z');
    svg.appendChild(p);
    return svg;
  }

  function renderFlagIcon(){
    const svg = $D('langFlag');
    svg.textContent = '';
    if (lang === 'am') {
      [['0','#078930'],['8','#FCDD09'],['16','#DA121A']].forEach(([y,c]) => {
        const r = document.createElementNS('http://www.w3.org/2000/svg','rect');
        r.setAttribute('width','24'); r.setAttribute('height','8'); r.setAttribute('y',y); r.setAttribute('fill',c);
        svg.appendChild(r);
      });
      const cir = document.createElementNS('http://www.w3.org/2000/svg','circle');
      cir.setAttribute('cx','12'); cir.setAttribute('cy','12'); cir.setAttribute('r','4.2'); cir.setAttribute('fill','#0F47AF');
      svg.appendChild(cir);
      const star = document.createElementNS('http://www.w3.org/2000/svg','circle');
      star.setAttribute('cx','12'); star.setAttribute('cy','12'); star.setAttribute('r','1.9');
      star.setAttribute('fill','none'); star.setAttribute('stroke','#FCDD09'); star.setAttribute('stroke-width','1');
      svg.appendChild(star);
    } else {
      const bg = document.createElementNS('http://www.w3.org/2000/svg','rect');
      bg.setAttribute('width','24'); bg.setAttribute('height','24'); bg.setAttribute('fill','#102B16');
      svg.appendChild(bg);
      const t = document.createElementNS('http://www.w3.org/2000/svg','text');
      t.setAttribute('x','12'); t.setAttribute('y','15.5'); t.setAttribute('text-anchor','middle');
      t.setAttribute('fill','#E5B642'); t.setAttribute('font-size','9.5'); t.setAttribute('font-weight','800');
      t.textContent = 'EN';
      svg.appendChild(t);
    }
  }

  function renderRestaurantInfo(){
    const panel = $D('restaurantInfoPanel');
    if (!panel) return;
    panel.textContent = '';
    if (!menuConfig) { panel.classList.add('hide'); return; }
    const instr = lang === 'am'
      ? (menuConfig.orderingInstructionsAmharic || menuConfig.orderingInstructionsEnglish || '')
      : (menuConfig.orderingInstructionsEnglish || menuConfig.orderingInstructionsAmharic || '');
    const rows = [
      menuConfig.contactPhone,
      menuConfig.contactAddress,
      menuConfig.contactHours,
      menuConfig.contactEmail,
      menuConfig.contactSocial,
      instr
    ].filter(v => v && String(v).trim().length > 0);
    if (!rows.length) { panel.classList.add('hide'); return; }
    panel.classList.remove('hide');
    const h = document.createElement('h2');
    h.textContent = tr().infoTitle;
    panel.appendChild(h);
    rows.forEach(txt => {
      const p = document.createElement('div');
      p.className = 'muted';
      p.style.padding = '3px 0';
      p.textContent = String(txt).trim();
      panel.appendChild(p);
    });
  }

  function applyStaticStrings(){
    const t = tr();
    document.documentElement.lang = lang;
    const cfgSub = menuConfig
      ? (lang === 'am' ? (menuConfig.restaurantSubtitleAmharic || menuConfig.restaurantSubtitleEnglish) : (menuConfig.restaurantSubtitleEnglish || menuConfig.restaurantSubtitleAmharic))
      : '';
    $D('brandTitle').textContent = (lang === 'am' && bizNameAm && bizNameAm !== bizNameEn) ? bizNameEn : (bizNameEn || bizNameAm);
    $D('brandSub').textContent = cfgSub || ((lang === 'am' && bizNameAm) ? (bizNameAm + ' • ' + t.sub) : t.sub);
    const logoUrl = menuConfig ? safeLocalAssetUrl(menuConfig.logoImageUrl) : null;
    const logoImg = $D('brandLogoImg');
    const logoSvg = $D('brandLogoSvg');
    if (logoUrl) {
      logoImg.onload = () => { logoImg.classList.remove('hide'); logoSvg.classList.add('hide'); };
      logoImg.onerror = () => { logoImg.classList.add('hide'); logoSvg.classList.remove('hide'); };
      if (logoImg.getAttribute('src') !== logoUrl) logoImg.src = logoUrl;
    } else {
      logoImg.removeAttribute('src');
      logoImg.classList.add('hide');
      logoSvg.classList.remove('hide');
    }
    $D('langLabel').textContent = t.langName;
    renderFlagIcon();
    $D('tableBadge').textContent = t.tablePrefix + ' • ' + tableName;
    $D('offlinePill').textContent = t.offlineBadge;
    $D('offlinePill').classList.toggle('hide', !isOfflineMode);
    $D('searchInput').placeholder = t.searchPh;
    $D('fltInStock').textContent = t.fltInStock;
    const allowFeatured = !menuConfig || menuConfig.showFeaturedSection !== false;
    $D('fltFeatured').classList.toggle('hide', !allowFeatured);
    if (!allowFeatured) filterFeatured = false;
    $D('fltFeatured').textContent = t.fltFeatured;
    $D('fltReset').textContent = t.fltReset;
    $D('fltInStock').classList.toggle('active', filterInStock);
    $D('fltFeatured').classList.toggle('active', filterFeatured);
    $D('filterBtn').classList.toggle('active', filterInStock || filterFeatured);
    renderRestaurantInfo();
    $D('favTitle').textContent = t.favTitle;
    $D('favSub').textContent = t.favSub;
    $D('cartTitle').textContent = t.cartTitle;
    $D('notesLbl').textContent = t.notesLbl;
    $D('orderNotes').placeholder = t.notesPh;
    $D('custNameLbl').textContent = t.custNameLbl;
    $D('custPhoneLbl').textContent = t.custPhoneLbl;
    $D('cashierConfirmHint').textContent = t.cashierConfirm;
    $D('placeOrderBtn').textContent = t.placeOrder + ' →';
    $D('acctTitle').textContent = t.acctTitle;
    $D('acctSub').textContent = t.acctSub;
    $D('acctNameLbl').textContent = t.custNameLbl;
    $D('acctPhoneLbl').textContent = t.custPhoneLbl;
    $D('saveAcctBtn').textContent = t.saveAcct;
    $D('refreshMenuBtn').textContent = t.refreshMenu;
    $D('lblNavHome').textContent = t.navHome;
    $D('lblNavFav').textContent = t.navFav;
    $D('lblNavCart').textContent = t.navCart;
    $D('lblNavAccount').textContent = t.navAccount;
    $D('detailAddBtn').textContent = t.addToCart;
    $D('detailOrderNowBtn').textContent = t.orderNow + ' →';
    $D('detailIngTitle').textContent = t.ingredients;
    $D('detailNoteLbl').textContent = t.itemNoteLbl;
    $D('detailNote').placeholder = t.itemNotePh;
  }

  function buildHeroSlides(){
    const t = tr();
    const coverUrl = menuConfig ? safeLocalAssetUrl(menuConfig.coverImageUrl) : null;
    const welcomeTitle = menuConfig
      ? (lang === 'am' ? (menuConfig.welcomeHeadlineAmharic || menuConfig.welcomeHeadlineEnglish) : (menuConfig.welcomeHeadlineEnglish || menuConfig.welcomeHeadlineAmharic))
      : '';
    const welcomeDesc = menuConfig
      ? (lang === 'am' ? (menuConfig.welcomeDescriptionAmharic || menuConfig.welcomeDescriptionEnglish) : (menuConfig.welcomeDescriptionEnglish || menuConfig.welcomeDescriptionAmharic))
      : '';
    if (banners && banners.length > 0) {
      return banners.map(b => ({
        title1: (lang === 'am' ? (b.titleAmharic || b.titleEnglish) : (b.titleEnglish || b.titleAmharic)) || welcomeTitle || t.heroWelcome1,
        title2: '',
        sub: (lang === 'am' ? (b.subtitleAmharic || b.subtitleEnglish) : (b.subtitleEnglish || b.subtitleAmharic)) || welcomeDesc || t.heroSub,
        cta: (lang === 'am' ? (b.ctaLabelAmharic || b.ctaLabelEnglish) : (b.ctaLabelEnglish || b.ctaLabelAmharic)) || t.heroCta,
        imageUrl: safeLocalAssetUrl(b.imageUrl) || coverUrl || null,
        targetCat: b.targetCategoryId || null,
        targetProd: b.targetProductId || null
      }));
    }
    const slides = [];
    const featuredWithImg = menuItems.filter(m => safeLocalAssetUrl(m.imageUrl) && m.inStock);
    const heroImg0 = coverUrl || (featuredWithImg.find(m => m.isFeatured) || featuredWithImg[0] || {}).imageUrl || null;
    slides.push({
      title1: welcomeTitle || t.heroWelcome1,
      title2: welcomeTitle ? '' : t.heroWelcome2,
      sub: welcomeDesc || t.heroSub,
      cta: t.heroCta,
      imageUrl: heroImg0,
      targetCat: null,
      targetProd: null
    });
    featuredWithImg.filter(m => m.isFeatured || m.imageUrl).slice(0, 2).forEach(m => {
      if (slides.length >= 3) return;
      if (slides[0].imageUrl === m.imageUrl && featuredWithImg.length > 1) return;
      slides.push({
        title1: itemName(m),
        title2: (!menuConfig || menuConfig.showPrices !== false) ? formatMoney(m.sellingPriceEtb, m.currencyOverride) : '',
        sub: itemDesc(m) || (lang === 'am' ? m.categoryNameAmharic || m.categoryName : m.categoryName),
        cta: t.orderNow,
        imageUrl: safeLocalAssetUrl(m.imageUrl),
        targetCat: null,
        targetProd: m.productId
      });
    });
    return slides;
  }

  function renderHero(){
    const heroWrap = $D('heroCarousel');
    if (menuConfig && menuConfig.showBanners === false) {
      if (heroTimer) { clearInterval(heroTimer); heroTimer = null; }
      heroWrap.classList.add('hide');
      return;
    }
    heroWrap.classList.remove('hide');
    const slides = buildHeroSlides();
    if (!slides.length) { heroWrap.classList.add('hide'); return; }
    if (heroIndex >= slides.length) heroIndex = 0;
    const s = slides[heroIndex];
    const slideEl = $D('heroSlide');
    slideEl.textContent = '';
    slideEl.className = 'hero-slide';
    if (s.imageUrl) {
      const img = document.createElement('img');
      img.className = 'hero-bg-img';
      img.src = s.imageUrl;
      img.alt = s.title1;
      img.onerror = () => { img.classList.add('hide'); };
      slideEl.appendChild(img);
    }
    const copy = document.createElement('div');
    copy.className = 'hero-copy';
    const h = document.createElement('h1');
    h.className = 'hero-title';
    h.textContent = s.title1;
    if (s.title2) {
      const acc = document.createElement('span');
      acc.className = 'hero-title-accent';
      acc.textContent = s.title2;
      h.appendChild(acc);
    }
    copy.appendChild(h);
    const sub = document.createElement('p');
    sub.className = 'hero-sub';
    sub.textContent = s.sub;
    copy.appendChild(sub);
    const cta = document.createElement('button');
    cta.type = 'button';
    cta.className = 'hero-cta';
    cta.textContent = s.cta + ' →';
    cta.onclick = () => {
      if (s.targetProd) {
        const found = menuItems.find(m => m.productId === s.targetProd);
        if (found) { openDetail(found); return; }
      }
      if (s.targetCat) {
        activeCat = s.targetCat; renderCats(); renderFoodGrid();
      }
      $D('catRow').scrollIntoView({behavior:'smooth', block:'start'});
    };
    copy.appendChild(cta);
    slideEl.appendChild(copy);

    const dots = $D('heroDots');
    dots.textContent = '';
    if (slides.length > 1) {
      slides.forEach((_, idx) => {
        const d = document.createElement('button');
        d.type = 'button';
        d.className = 'hero-dot' + (idx === heroIndex ? ' active' : '');
        d.setAttribute('aria-label', 'Slide ' + (idx + 1));
        d.onclick = () => { heroIndex = idx; renderHero(); };
        dots.appendChild(d);
      });
    }
    if (heroTimer) clearInterval(heroTimer);
    if (slides.length > 1) {
      heroTimer = setInterval(() => {
        if (activeTab !== 'home' || !$D('detailOverlay').classList.contains('hide')) return;
        heroIndex = (heroIndex + 1) % slides.length;
        renderHero();
      }, 6000);
    }
  }

  function renderCats(){
    const row = $D('catRow');
    row.textContent = '';
    const allBtn = document.createElement('button');
    allBtn.type = 'button';
    allBtn.className = 'cat' + (activeCat === 'ALL' ? ' active' : '');
    allBtn.textContent = tr().allCat;
    allBtn.onclick = () => { activeCat = 'ALL'; renderCats(); renderFoodGrid(); };
    row.appendChild(allBtn);

    const effectiveCats = categories.length > 0 ? categories : deriveCatsFromItems();
    effectiveCats.forEach(c => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'cat' + (activeCat === c.categoryId ? ' active' : '');
      const label = (c.emojiIcon ? (c.emojiIcon + ' ') : '') + catName(c);
      btn.textContent = label.trim() || c.categoryId;
      btn.onclick = () => { activeCat = c.categoryId; renderCats(); renderFoodGrid(); };
      row.appendChild(btn);
    });
  }

  function deriveCatsFromItems(){
    const map = {};
    menuItems.forEach(m => {
      const id = m.categoryId || m.categoryName || 'general';
      if (!map[id]) {
        map[id] = {
          categoryId: id,
          nameEnglish: m.categoryName || 'Menu',
          nameAmharic: m.categoryNameAmharic || m.categoryName || 'ምናሌ',
          emojiIcon: ''
        };
      }
    });
    return Object.values(map);
  }

  function filteredItems(){
    const q = searchQuery.trim().toLowerCase();
    return menuItems.filter(m => {
      if (activeCat !== 'ALL') {
        const key = m.categoryId || m.categoryName || 'general';
        if (key !== activeCat && m.categoryName !== activeCat) return false;
      }
      if (filterInStock && !m.inStock) return false;
      if (filterFeatured && !m.isFeatured) return false;
      if (q) {
        const hay = [
          m.nameEnglish, m.nameAmharic, m.descriptionEnglish, m.descriptionAmharic,
          m.categoryName, m.categoryNameAmharic, m.ingredients
        ].join(' ').toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }

  function buildFoodCard(item){
    const isFav = favorites.includes(item.productId);
    const inCartQty = cart[item.productId] ? cart[item.productId].qty : 0;
    const card = document.createElement('article');
    card.className = 'food-card';
    card.onclick = () => openDetail(item);

    const media = document.createElement('div');
    media.className = 'food-media';
    if (item.imageUrl) {
      const img = document.createElement('img');
      img.src = item.imageUrl;
      img.alt = itemName(item);
      img.loading = 'lazy';
      img.onerror = () => {
        img.remove();
        media.appendChild(makePlaceholder(item));
      };
      media.appendChild(img);
    } else {
      media.appendChild(makePlaceholder(item));
    }

    const badgeText = item.badge || (item.isPopular ? tr().popular : '');
    if (badgeText) {
      const b = document.createElement('span');
      b.className = 'food-badge';
      b.textContent = badgeText;
      media.appendChild(b);
    }
    const favBtn = document.createElement('button');
    favBtn.type = 'button';
    favBtn.className = 'fav-btn' + (isFav ? ' active' : '');
    favBtn.setAttribute('aria-label', 'Favorite');
    favBtn.appendChild(heartSvg(isFav));
    favBtn.onclick = (e) => {
      e.stopPropagation();
      toggleFavorite(item.productId);
    };
    media.appendChild(favBtn);
    card.appendChild(media);

    const info = document.createElement('div');
    info.className = 'food-info';
    const title = document.createElement('div');
    title.className = 'food-name';
    title.textContent = itemName(item);
    info.appendChild(title);

    if (typeof item.rating === 'number' && item.rating > 0) {
      const sr = document.createElement('div');
      sr.className = 'stars-row';
      const st = document.createElement('span');
      st.className = 'stars';
      const filled = Math.max(1, Math.min(5, Math.round(item.rating)));
      st.textContent = '★'.repeat(filled) + '☆'.repeat(5 - filled);
      const sc = document.createElement('span');
      sc.textContent = '(' + item.rating.toFixed(1) + ')';
      sr.appendChild(st); sr.appendChild(sc);
      info.appendChild(sr);
    }

    const foot = document.createElement('div');
    foot.className = 'food-foot';
    const price = document.createElement('div');
    price.className = 'food-price';
    if (!menuConfig || menuConfig.showPrices !== false) {
      price.textContent = formatMoney(item.sellingPriceEtb, item.currencyOverride);
    }
    foot.appendChild(price);

    if (item.inStock) {
      const add = document.createElement('button');
      add.type = 'button';
      add.className = 'add-circle';
      add.setAttribute('aria-label', tr().addToCart);
      add.textContent = '+';
      if (inCartQty > 0) {
        const mq = document.createElement('span');
        mq.className = 'mini-qty';
        mq.textContent = String(inCartQty);
        add.appendChild(mq);
      }
      add.onclick = (e) => {
        e.stopPropagation();
        addToCart(item, 1, '');
        showNotice(itemName(item) + ' — ' + tr().addedToast, 'ok');
        setTimeout(() => { if ($D('noticeBar').textContent.includes(tr().addedToast)) showNotice(''); }, 1800);
      };
      foot.appendChild(add);
    } else {
      const oos = document.createElement('span');
      oos.className = 'oos-pill';
      oos.textContent = tr().outOfStock;
      foot.appendChild(oos);
    }
    info.appendChild(foot);
    card.appendChild(info);
    return card;
  }

  function makePlaceholder(item){
    const ph = document.createElement('div');
    ph.className = 'food-placeholder';
    const sp = document.createElement('span');
    sp.textContent = item.emojiIcon || '🍽';
    ph.appendChild(sp);
    return ph;
  }

  function renderFoodGrid(){
    const grid = $D('foodGrid');
    grid.textContent = '';
    const list = filteredItems();
    if (!list.length) {
      const emp = document.createElement('div');
      emp.className = 'empty-card';
      const h = document.createElement('h3'); h.textContent = tr().emptyTitle;
      const p = document.createElement('p'); p.textContent = tr().emptySub;
      emp.appendChild(h); emp.appendChild(p);
      grid.appendChild(emp);
      return;
    }
    list.forEach(item => grid.appendChild(buildFoodCard(item)));
  }

  function renderFavorites(){
    const grid = $D('favGrid');
    grid.textContent = '';
    const list = menuItems.filter(m => favorites.includes(m.productId));
    if (!list.length) {
      const emp = document.createElement('div');
      emp.className = 'empty-card';
      const p = document.createElement('p'); p.textContent = tr().favEmpty;
      emp.appendChild(p);
      grid.appendChild(emp);
      return;
    }
    list.forEach(item => grid.appendChild(buildFoodCard(item)));
  }

  function toggleFavorite(productId){
    const idx = favorites.indexOf(productId);
    if (idx >= 0) favorites.splice(idx, 1);
    else favorites.push(productId);
    saveJson(favKey, favorites);
    renderFoodGrid();
    renderFavorites();
    if (detailItem && detailItem.productId === productId) {
      const isFav = favorites.includes(productId);
      const fb = $D('detailFavBtn');
      fb.textContent = '';
      fb.classList.toggle('active', isFav);
      fb.appendChild(heartSvg(isFav));
    }
  }

  function openDetail(item){
    detailItem = item;
    detailQty = 1;
    $D('detailMedia').textContent = '';
    if (item.imageUrl) {
      const img = document.createElement('img');
      img.src = item.imageUrl; img.alt = itemName(item);
      img.onerror = () => {
        img.remove();
        const ph = document.createElement('div');
        ph.className = 'detail-hero-ph';
        ph.textContent = item.emojiIcon || '🍽';
        $D('detailMedia').appendChild(ph);
      };
      $D('detailMedia').appendChild(img);
    } else {
      const ph = document.createElement('div');
      ph.className = 'detail-hero-ph';
      ph.textContent = item.emojiIcon || '🍽';
      $D('detailMedia').appendChild(ph);
    }
    const isFav = favorites.includes(item.productId);
    const fb = $D('detailFavBtn');
    fb.textContent = ''; fb.classList.toggle('active', isFav); fb.appendChild(heartSvg(isFav));

    $D('detailTitle').textContent = itemName(item);
    const rat = $D('detailRating');
    if (typeof item.rating === 'number' && item.rating > 0) {
      rat.textContent = '';
      rat.classList.remove('hide');
      const st = document.createElement('span'); st.className = 'stars';
      const filled = Math.max(1, Math.min(5, Math.round(item.rating)));
      st.textContent = '★'.repeat(filled) + '☆'.repeat(5 - filled);
      const sc = document.createElement('span'); sc.textContent = '(' + item.rating.toFixed(1) + ')';
      rat.appendChild(st); rat.appendChild(sc);
    } else {
      rat.classList.add('hide');
    }

    const desc = itemDesc(item);
    $D('detailDesc').textContent = desc || (lang === 'am' ? (item.categoryNameAmharic || item.categoryName || '') : (item.categoryName || ''));
    const showPrices = !menuConfig || menuConfig.showPrices !== false;
    const priceEl = $D('detailPrice');
    priceEl.classList.toggle('hide', !showPrices);
    priceEl.textContent = showPrices ? formatMoney(item.sellingPriceEtb, item.currencyOverride) : '';

    const chips = $D('detailMetaChips');
    chips.textContent = '';
    const metaList = [];
    const showPrep = !menuConfig || menuConfig.showPrepTime !== false;
    const showAllergens = !menuConfig || menuConfig.showAllergens !== false;
    const showCalories = !menuConfig || menuConfig.showCalories !== false;
    if (showPrep && item.prepTimeMinutes) metaList.push('⏱ ' + item.prepTimeMinutes + ' ' + tr().prepMin);
    if (item.servingSizeLabel) metaList.push(tr().serving + ': ' + item.servingSizeLabel);
    if (showCalories && item.caloriesKcal !== null && item.caloriesKcal !== undefined) metaList.push(item.caloriesKcal + ' kcal');
    if (showAllergens && item.allergens) metaList.push(tr().allergens + ': ' + item.allergens);
    if (item.prepNotes) metaList.push(tr().prepNote + ': ' + item.prepNotes);
    if (metaList.length) {
      chips.classList.remove('hide');
      metaList.forEach(txt => {
        const c = document.createElement('span'); c.className = 'detail-chip'; c.textContent = txt;
        chips.appendChild(c);
      });
    } else {
      chips.classList.add('hide');
    }

    const ingWrap = $D('detailIngWrap');
    const ingRow = $D('detailIngRow');
    ingRow.textContent = '';
    const showIngredients = !menuConfig || menuConfig.showIngredients !== false;
    const ingList = showIngredients ? (item.ingredients || '').split(/[,፣;]+/).map(s => s.trim()).filter(Boolean) : [];
    if (ingList.length > 0) {
      ingWrap.classList.remove('hide');
      ingList.slice(0, 10).forEach(name => {
        const box = document.createElement('div'); box.className = 'ing-chip';
        const cir = document.createElement('div'); cir.className = 'ing-circle';
        cir.textContent = Array.from(name)[0] || '•';
        const lb = document.createElement('div'); lb.className = 'ing-label'; lb.textContent = name;
        box.appendChild(cir); box.appendChild(lb);
        ingRow.appendChild(box);
      });
    } else {
      ingWrap.classList.add('hide');
    }

    $D('detailQty').textContent = String(detailQty);
    $D('detailNote').value = (cart[item.productId] && cart[item.productId].notes) || '';
    $D('detailAddBtn').disabled = !item.inStock;
    $D('detailOrderNowBtn').disabled = !item.inStock;
    $D('detailAddBtn').textContent = item.inStock ? tr().addToCart : tr().outOfStock;
    $D('detailOrderNowBtn').textContent = item.inStock ? (tr().orderNow + ' →') : tr().outOfStock;
    $D('detailOverlay').classList.remove('hide');
    document.body.style.overflow = 'hidden';
  }

  function closeDetail(){
    detailItem = null;
    $D('detailOverlay').classList.add('hide');
    document.body.style.overflow = '';
  }

  function addToCart(item, qty, notes){
    pendingIdempKey = '';
    const prev = cart[item.productId];
    const nextQty = (prev ? prev.qty : 0) + qty;
    cart[item.productId] = {
      productId: item.productId,
      qty: nextQty,
      notes: notes !== undefined && notes !== '' ? notes : (prev ? prev.notes : '')
    };
    saveJson(cartKey, cart);
    updateCartBadge();
    renderFoodGrid();
    renderFavorites();
    renderCart();
  }

  function setCartQty(productId, qty, notes){
    pendingIdempKey = '';
    if (qty <= 0) delete cart[productId];
    else cart[productId] = {
      productId,
      qty,
      notes: notes !== undefined ? notes : ((cart[productId] && cart[productId].notes) || '')
    };
    saveJson(cartKey, cart);
    updateCartBadge();
    renderFoodGrid();
    renderFavorites();
    renderCart();
  }

  function updateCartBadge(){
    let count = 0;
    Object.values(cart).forEach(c => { count += (c.qty || 0); });
    const badge = $D('navCartBadge');
    badge.textContent = String(count);
  }

  function renderCart(){
    const listEl = $D('cartItems');
    const checkoutPanel = $D('cartCheckoutPanel');
    listEl.textContent = '';
    const entries = Object.values(cart).filter(c => c && c.qty > 0);
    if (!entries.length) {
      checkoutPanel.classList.add('hide');
      const emp = document.createElement('div');
      emp.className = 'muted'; emp.style.padding = '12px 0'; emp.textContent = tr().cartEmpty;
      listEl.appendChild(emp);
      return;
    }
    checkoutPanel.classList.remove('hide');
    let est = 0;
    entries.forEach(entry => {
      const item = menuItems.find(m => m.productId === entry.productId);
      if (!item) return;
      est += Number(item.sellingPriceEtb) * entry.qty;
      const row = document.createElement('div');
      row.className = 'cart-item';
      const th = document.createElement('div'); th.className = 'cart-thumb';
      if (item.imageUrl) {
        const im = document.createElement('img'); im.src = item.imageUrl; im.alt = itemName(item);
        th.appendChild(im);
      } else {
        th.textContent = item.emojiIcon || '🍽';
      }
      row.appendChild(th);

      const body = document.createElement('div'); body.className = 'cart-body';
      const ttl = document.createElement('div'); ttl.className = 'cart-title'; ttl.textContent = itemName(item);
      const pr = document.createElement('div'); pr.className = 'muted';
      pr.textContent = formatMoney(item.sellingPriceEtb) + ' × ' + entry.qty + ' = ' + formatMoney(Number(item.sellingPriceEtb) * entry.qty);
      body.appendChild(ttl); body.appendChild(pr);
      if (entry.notes) {
        const nt = document.createElement('div'); nt.className = 'muted'; nt.style.fontStyle = 'italic'; nt.textContent = entry.notes;
        body.appendChild(nt);
      }
      const ctr = document.createElement('div'); ctr.className = 'cart-controls';
      const stp = document.createElement('div'); stp.className = 'stepper-sm';
      const mn = document.createElement('button'); mn.type = 'button'; mn.textContent = '−';
      mn.onclick = () => setCartQty(item.productId, entry.qty - 1);
      const qvEl = document.createElement('span'); qvEl.textContent = String(entry.qty);
      const pl = document.createElement('button'); pl.type = 'button'; pl.textContent = '+';
      pl.onclick = () => setCartQty(item.productId, entry.qty + 1);
      stp.appendChild(mn); stp.appendChild(qvEl); stp.appendChild(pl);
      const rm = document.createElement('button'); rm.type = 'button'; rm.className = 'remove-btn';
      rm.textContent = tr().remove;
      rm.onclick = () => setCartQty(item.productId, 0);
      ctr.appendChild(stp); ctr.appendChild(rm);
      body.appendChild(ctr);
      row.appendChild(body);
      listEl.appendChild(row);
    });
    const sumEl = $D('cartSummary');
    sumEl.textContent = '';
    const line = document.createElement('div');
    line.className = 'summary-line summary-total';
    const l1 = document.createElement('span'); l1.textContent = tr().estSubtotal;
    const l2 = document.createElement('span'); l2.textContent = formatMoney(est);
    line.appendChild(l1); line.appendChild(l2);
    sumEl.appendChild(line);
  }

  function renderOrderStatus(o){
    const panel = $D('orderStatusPanel');
    panel.classList.remove('hide');
    panel.textContent = '';
    const badge = document.createElement('span');
    badge.className = 'status-pill ' + (o.status === 'COMPLETED' ? 'st-ok' : (o.status === 'CANCELLED' ? 'st-err' : 'st-pending'));
    badge.textContent = String(o.status || '').replace(/_/g, ' ');
    panel.appendChild(badge);
    const h = document.createElement('h2');
    h.style.marginTop = '8px';
    h.textContent = (o.tableName ? (o.tableName + ' • ') : '') + tr().orderRef + ' ' + o.orderId;
    panel.appendChild(h);
    const tot = document.createElement('div');
    tot.style.fontWeight = '800'; tot.style.color = '#102B16';
    tot.textContent = formatMoney(o.totalEtb);
    panel.appendChild(tot);
    const p = document.createElement('div');
    p.className = 'muted'; p.style.marginTop = '4px';
    p.textContent = tr().paymentLbl + o.paymentStatus + tr().paymentNote;
    panel.appendChild(p);
  }

  function switchTab(tab){
    activeTab = tab;
    $D('viewHome').classList.toggle('hide', tab !== 'home');
    $D('viewFav').classList.toggle('hide', tab !== 'fav');
    $D('viewCart').classList.toggle('hide', tab !== 'cart');
    $D('viewAccount').classList.toggle('hide', tab !== 'account');
    document.querySelectorAll('.nav-btn').forEach(b => b.classList.toggle('active', b.getAttribute('data-tab') === tab));
    if (tab === 'fav') renderFavorites();
    if (tab === 'cart') renderCart();
    window.scrollTo(0, 0);
  }

  async function apiJson(url, opts){
    const res = await fetch(url, opts);
    const data = await res.json().catch(() => ({error:'INVALID_JSON', message:'Invalid response'}));
    if (!res.ok) throw {status: res.status, data};
    return data;
  }

  function applyMenuPayload(data, offline){
    isOfflineMode = !!offline;
    if (data.businessNameEnglish) bizNameEn = data.businessNameEnglish;
    if (data.businessNameAmharic) bizNameAm = data.businessNameAmharic;
    if (data.tableName) tableName = data.tableName;
    if (data.currencyCode) currencyCode = data.currencyCode;
    if (data.currencySymbol) currencySymbol = data.currencySymbol;
    menuConfig = (data.config && typeof data.config === 'object') ? data.config : null;
    if (menuConfig) {
      if (menuConfig.restaurantNameEnglish && !data.businessNameEnglish) bizNameEn = menuConfig.restaurantNameEnglish;
      if (menuConfig.restaurantNameAmharic && !data.businessNameAmharic) bizNameAm = menuConfig.restaurantNameAmharic;
      if (menuConfig.currencySymbol && !data.currencySymbol) currencySymbol = menuConfig.currencySymbol;
    }
    categories = Array.isArray(data.categories) ? data.categories : [];
    banners = Array.isArray(data.banners) ? data.banners : [];
    menuItems = Array.isArray(data.items) ? data.items : [];
    applyStaticStrings();
    renderHero();
    renderCats();
    renderFoodGrid();
    renderFavorites();
    renderCart();
    updateCartBadge();
  }

  async function ensureSession(name, phone){
    const payload = {
      businessId: biz, tableId: tid, qrVersion: qv, sig: sig,
      existingSessionToken: sessionToken || null,
      customerName: name || '', customerPhone: phone || ''
    };
    const data = await apiJson('/api/qr/v1/session', {
      method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(payload)
    });
    sessionToken = data.sessionToken;
    localStorage.setItem(sessKey, sessionToken);
    if (data.customerName) {
      $D('cartCustName').value = data.customerName;
      $D('acctName').value = data.customerName;
    }
    if (data.customerPhone) {
      $D('cartCustPhone').value = data.customerPhone;
      $D('acctPhone').value = data.customerPhone;
    }
    if (data.isReturningCustomer && data.customerName) {
      showNotice(tr().welcomeBack + data.customerName + tr().prevOrders + data.previousOrderCount, 'ok');
    }
    return data;
  }

  async function loadMenu(){
    const q = new URLSearchParams({v: ver, biz, tid, qv: String(qv), sig}).toString();
    try {
      const data = await apiJson('/api/qr/v1/menu?' + q);
      saveJson(menuCacheKey, data);
      applyMenuPayload(data, false);
    } catch (_) {
      const cached = loadJson(menuCacheKey, null);
      if (cached && Array.isArray(cached.items)) {
        applyMenuPayload(cached, true);
      } else {
        showNotice(tr().connectErr, 'err');
      }
    }
  }

  async function submitOrder(){
    const entries = Object.values(cart).filter(c => c && c.qty > 0);
    if (!entries.length) return;
    if (!pendingIdempKey) pendingIdempKey = makeUuid();
    const btn = $D('placeOrderBtn');
    btn.disabled = true;
    btn.textContent = tr().sending;
    try {
      const cName = ($D('cartCustName').value || $D('acctName').value || '').trim();
      const cPhone = ($D('cartCustPhone').value || $D('acctPhone').value || '').trim();
      if (!sessionToken) await ensureSession(cName, cPhone);
      const payload = {
        businessId: biz, tableId: tid, qrVersion: qv, sig: sig,
        sessionToken: sessionToken,
        idempotencyKey: pendingIdempKey,
        customerName: cName,
        customerPhone: cPhone,
        notes: $D('orderNotes').value.trim(),
        items: entries.map(c => ({
          productId: c.productId,
          quantity: c.qty,
          weightKg: 0,
          cookingStyle: '',
          specialNotes: c.notes || ''
        }))
      };
      const data = await apiJson('/api/qr/v1/orders', {
        method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(payload)
      });
      cart = {}; saveJson(cartKey, cart); pendingIdempKey = '';
      $D('orderNotes').value = '';
      activeOrderId = data.orderId;
      localStorage.setItem(orderKey, activeOrderId);
      updateCartBadge(); renderFoodGrid(); renderCart(); renderOrderStatus(data);
      startPolling(activeOrderId);
      showNotice(tr().orderReceived + data.orderId, 'ok');
      switchTab('account');
    } catch (e) {
      const msg = (e && e.data && e.data.message) ? e.data.message : tr().orderOfflineErr;
      showNotice(msg, 'err');
    } finally {
      btn.disabled = false;
      btn.textContent = tr().placeOrder + ' →';
    }
  }

  function startPolling(orderId){
    if (pollTimer) clearInterval(pollTimer);
    const poll = async () => {
      if (!sessionToken || !orderId) return;
      try {
        const q = new URLSearchParams({biz, orderId, sessionToken}).toString();
        const o = await apiJson('/api/qr/v1/orders/status?' + q);
        renderOrderStatus(o);
        if (o.status === 'COMPLETED' || o.status === 'CANCELLED') {
          clearInterval(pollTimer); pollTimer = null;
        }
      } catch (_) {}
    };
    poll();
    pollTimer = setInterval(poll, 5000);
  }

  // Event bindings
  $D('langBtn').onclick = () => {
    lang = (lang === 'am') ? 'en' : 'am';
    localStorage.setItem(langKey, lang);
    applyStaticStrings();
    renderHero(); renderCats(); renderFoodGrid(); renderFavorites(); renderCart();
    if (detailItem) openDetail(detailItem);
  };
  $D('searchInput').oninput = (e) => { searchQuery = e.target.value || ''; renderFoodGrid(); };
  $D('filterBtn').onclick = () => $D('filterPanel').classList.toggle('hide');
  $D('fltInStock').onclick = () => { filterInStock = !filterInStock; applyStaticStrings(); renderFoodGrid(); };
  $D('fltFeatured').onclick = () => { filterFeatured = !filterFeatured; applyStaticStrings(); renderFoodGrid(); };
  $D('fltReset').onclick = () => {
    filterInStock = false; filterFeatured = false; searchQuery = ''; activeCat = 'ALL';
    $D('searchInput').value = '';
    applyStaticStrings(); renderCats(); renderFoodGrid();
  };

  $D('detailBackBtn').onclick = closeDetail;
  $D('detailFavBtn').onclick = () => { if (detailItem) toggleFavorite(detailItem.productId); };
  $D('detailMinus').onclick = () => { detailQty = Math.max(1, detailQty - 1); $D('detailQty').textContent = String(detailQty); };
  $D('detailPlus').onclick = () => { detailQty = Math.min(99, detailQty + 1); $D('detailQty').textContent = String(detailQty); };
  $D('detailAddBtn').onclick = () => {
    if (!detailItem || !detailItem.inStock) return;
    addToCart(detailItem, detailQty, $D('detailNote').value.trim());
    showNotice(itemName(detailItem) + ' — ' + tr().addedToast, 'ok');
    closeDetail();
  };
  $D('detailOrderNowBtn').onclick = () => {
    if (!detailItem || !detailItem.inStock) return;
    addToCart(detailItem, detailQty, $D('detailNote').value.trim());
    closeDetail();
    switchTab('cart');
  };

  $D('placeOrderBtn').onclick = submitOrder;
  $D('saveAcctBtn').onclick = () => {
    ensureSession($D('acctName').value.trim(), $D('acctPhone').value.trim())
      .then(() => showNotice(tr().acctSaved, 'ok'))
      .catch(e => showNotice((e && e.data && e.data.message) || tr().connectErr, 'err'));
  };
  $D('refreshMenuBtn').onclick = () => loadMenu();
  document.querySelectorAll('.nav-btn').forEach(btn => {
    btn.onclick = () => switchTab(btn.getAttribute('data-tab'));
  });

  // Boot: show cached menu instantly if present, then refresh live from Cashier port 8091
  applyStaticStrings();
  updateCartBadge();
  const cachedBoot = loadJson(menuCacheKey, null);
  if (cachedBoot && Array.isArray(cachedBoot.items)) {
    applyMenuPayload(cachedBoot, false);
  }
  loadMenu();
  if (sessionToken) {
    ensureSession('', '').then(() => {
      if (activeOrderId) startPolling(activeOrderId);
    }).catch(() => { sessionToken = ''; localStorage.removeItem(sessKey); });
  }
})();
</script>
</body>
</html>"""
  }

  private fun escapeHtml(raw: String): String = buildString(raw.length) {
    for (c in raw) {
      when (c) {
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '&' -> append("&amp;")
        '"' -> append("&quot;")
        '\'' -> append("&#39;")
        else -> append(c)
      }
    }
  }

  private fun escapeJs(raw: String): String = buildString(raw.length) {
    for (c in raw) {
      when (c) {
        '\\' -> append("\\\\")
        '\'' -> append("\\'")
        '"' -> append("\\\"")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '<' -> append("\\u003C")
        '>' -> append("\\u003E")
        else -> append(c)
      }
    }
  }
}
