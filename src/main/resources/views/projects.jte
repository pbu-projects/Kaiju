@param String query
@param String location
@param String type
@param boolean partial

@if(partial)
        <div id="discovery-results-shell">
            <!-- Scheduled Shifts Queue -->
            <section id="scheduled-shifts-queue" aria-label="Scheduled Shift Opportunities">
                <div id="shifts-grid" class="cards-grid"></div>

                <!-- Related Opportunities Preview Section -->
                <div id="related-preview-section" style="margin-top: 32px; padding-top: 20px; border-top: 1px solid var(--border-light);">
                    <div style="margin-bottom: 12px;">
                        <h2 style="margin: 0; font-size: 1.1rem; font-weight: 700;">Also in your area: Walk-in &amp; Regional ways to help</h2>
                        <p style="margin: 2px 0 0; font-size: 0.82rem; color: var(--text-muted);">Drop-in pantries and flexible responder rosters.</p>
                    </div>
                    <div id="related-preview-grid" class="cards-grid"></div>
                </div>
            </section>

            <!-- Dedicated Open Door Queue -->
            <section id="related-opportunities-queue" style="display: none;" aria-label="Open Door and Regional Opportunities">
                <div id="related-grid" class="cards-grid"></div>
            </section>
        </div>
@else
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>volunteer.monster: Volunteer Project Discovery</title>
    <link rel="icon" href="data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'><rect width='100' height='100' rx='24' fill='%234A2545'/><text x='50' y='65' font-family='system-ui,sans-serif' font-weight='800' font-size='44' fill='white' text-anchor='middle'>VM</text></svg>">
    <link
        rel="stylesheet"
        href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"
        integrity="sha256-p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY="
        crossorigin=""
    />
    <link rel="preconnect" href="https://fonts.googleapis.com">
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
    <link href="https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,600;700&family=JetBrains+Mono:wght@400;500;600;700&family=Plus+Jakarta+Sans:wght@600;700;800&family=Public+Sans:wght@400;500;600;700&display=swap" rel="stylesheet">
    <link rel="stylesheet" href="/css/volunteer-monster.css" />
    <style>
        :root {
            /* 1. Base Canvas & Surfaces (85%) */
            --canvas-bg: #F6F3EE;            /* Warm Map Parchment */
            --bg: #F6F3EE;
            --bg-subtle: #F6F3EE;
            --card-surface: #FFFFFF;         /* Field Card White */
            --footer-surface: #F9F7F3;       /* Soft Parchment Tint */

            /* 2. Inks & Typography */
            --cast-iron: #221B24;            /* Deep Aubergine-Charcoal (15.4:1 contrast) */
            --text-main: #221B24;
            --title-espresso: #221B24;
            --text-muted: #524856;           /* Warm Plum-Slate (7.8:1 contrast) */
            --text-subtle: #796E7E;
            --slate-graphite: #524856;

            /* 3. Boundaries & Dividing Inks */
            --border: #DBD3CA;               /* Warm Stone Rule */
            --border-light: #EBE4DC;
            --card-border: #DBD3CA;
            --card-border-subtle: #EBE4DC;
            --galvanized-zinc: #8C847E;

            /* 4. Primary Brand Action (10%) */
            --action-primary: #4A2545;       /* Civic Aubergine (Plum, 11.8:1 contrast) */
            --action-primary-hover: #361932; /* Deepened Plum */
            --action-primary-active: #291126;
            --action-primary-tint: #F3EDF5;  /* Soft Plum Tint */
            --action-primary-border: #C8B9CC;
            --action-ranger-green: #4A2545;  /* Aliases for semantic mapping */
            --action-ranger-hover: #361932;
            --action-ranger-active: #291126;
            --action-ranger-tint: #F3EDF5;
            --action-ranger-border: #C8B9CC;
            --teal-700: #4A2545;
            --teal-800: #361932;
            --teal-50: #F3EDF5;
            --teal-200: #C8B9CC;

            /* 5. Signature Stamps & Scarcity (10% & 5%) */
            --stamp-amber-ink: #965300;      /* Sunlit Amber-Gold (5.3:1 contrast) */
            --stamp-amber-fill: #FDF6EC;     /* Warm Marigold Tint */
            --accent-canyon: #965300;
            --accent-canyon-hover: #7E4500;
            --accent-canyon-tint: #FDF6EC;
            --accent-canyon-border: #E8C89A;
            --rust-vermilion: #965300;
            --rust-vermilion-hover: #7E4500;
            --rust-vermilion-tint: #FDF6EC;

            /* 6. Secondary Chips */
            --chip-trailhead-sand: #ECE6DF;  /* Warm Stone Sand */
            --chip-trailhead-text: #221B24;
            --warm-chalk-chip: #ECE6DF;
            --warm-chalk-text: #221B24;

            /* 7. Status Indicators */
            --verified-ink: #4A2545;         /* Civic Aubergine */
            --verified-fill: #F3EDF5;        /* Soft Plum Tint */
            --forest-moss: #4A2545;
            --forest-moss-bg: #F3EDF5;
            --amber-ochre: #965300;          /* Amber-Ochre Scarcity */
            --amber-ochre-bg: #FDF6EC;
            --blue-700: #254A6E;
            --blue-50: #EEF4F8;
            --amber-800: #965300;
            --amber-50: #FDF6EC;
            --green-800: #4A2545;
            --green-50: #F3EDF5;

            /* 8. Radii, Shadows & Focus Ring */
            --radius-sm: 4px;
            --radius-md: 6px;
            --radius-lg: 8px;
            --radius-card: 12px;
            --radius-pill: 9999px;
            --shadow-sm: 0 1px 2px rgba(34, 27, 36, 0.04);
            --shadow-md: 0 2px 6px rgba(34, 27, 36, 0.06);
            --shadow-lg: 0 8px 24px rgba(34, 27, 36, 0.12);
            --font-stack: "Public Sans", "Inter", system-ui, -apple-system, sans-serif;
            --font-title: "Fraunces", "Plus Jakarta Sans", Georgia, serif;
            --font-body: "Public Sans", "Inter", system-ui, -apple-system, sans-serif;
            --font-mono: "JetBrains Mono", ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
        }

        * {
            box-sizing: border-box;
        }

        body {
            margin: 0;
            padding: 0;
            background-color: var(--canvas-bg);
            background-image: 
                repeating-linear-gradient(
                    0deg,
                    rgba(34, 27, 36, 0.02) 0px,
                    rgba(34, 27, 36, 0.02) 1px,
                    transparent 1px,
                    transparent 3px
                ),
                repeating-linear-gradient(
                    90deg,
                    rgba(34, 27, 36, 0.02) 0px,
                    rgba(34, 27, 36, 0.02) 1px,
                    transparent 1px,
                    transparent 4px
                ),
                radial-gradient(rgba(34, 27, 36, 0.03) 1px, transparent 0);
            background-size: 100% 100%, 100% 100%, 16px 16px;
            color: var(--cast-iron);
            font-family: var(--font-body);
            line-height: 1.45;
            -webkit-font-smoothing: antialiased;
        }

        /* 1. Calm, Focused Header */
        .site-header {
            position: sticky;
            top: 0;
            z-index: 200;
            background-color: var(--canvas-bg);
            background-image: 
                repeating-linear-gradient(
                    0deg,
                    rgba(34, 27, 36, 0.02) 0px,
                    rgba(34, 27, 36, 0.02) 1px,
                    transparent 1px,
                    transparent 3px
                ),
                repeating-linear-gradient(
                    90deg,
                    rgba(34, 27, 36, 0.02) 0px,
                    rgba(34, 27, 36, 0.02) 1px,
                    transparent 1px,
                    transparent 4px
                ),
                radial-gradient(rgba(34, 27, 36, 0.03) 1px, transparent 0);
            background-size: 100% 100%, 100% 100%, 16px 16px;
            border-bottom: none;
            padding: 10px 16px;
        }

        .header-content {
            max-width: 1280px;
            margin: 0 auto;
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 12px;
        }

        .brand-link {
            display: inline-flex;
            align-items: center;
            gap: 7px;
            text-decoration: none;
            color: var(--action-ranger-green);
            font-weight: 700;
            font-size: 1.15rem;
            letter-spacing: -0.02em;
            flex-shrink: 0;
        }

        .brand-badge {
            min-width: 28px;
            height: 28px;
            padding: 0 5px;
            border-radius: 7px;
            background: var(--action-primary);
            color: #ffffff;
            display: inline-flex;
            align-items: center;
            justify-content: center;
            font-size: 0.78rem;
            font-weight: 800;
            letter-spacing: -0.02em;
        }

        /* Calm Resting Search Capsule (Tap to Expand on Mobile) */
        .search-capsule-trigger {
            flex: 1;
            max-width: 580px;
            min-height: 44px;
            display: flex;
            align-items: center;
            justify-content: space-between;
            background: var(--bg);
            border: 1px solid var(--border);
            border-radius: var(--radius-pill);
            box-shadow: var(--shadow-sm);
            padding: 6px 14px;
            cursor: pointer;
            gap: 8px;
            transition: box-shadow 0.15s ease, border-color 0.15s ease;
            text-align: left;
            font-family: inherit;
        }

        .search-capsule-trigger:hover {
            border-color: var(--action-ranger-green);
            box-shadow: var(--shadow-md);
        }

        .search-capsule-trigger:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .capsule-main-text {
            font-size: 0.84rem;
            font-weight: 600;
            color: var(--text-main);
            white-space: nowrap;
            overflow: hidden;
            text-overflow: ellipsis;
        }

        .capsule-sub-text {
            font-size: 0.76rem;
            color: var(--text-muted);
            white-space: nowrap;
            overflow: hidden;
            text-overflow: ellipsis;
        }

        .capsule-icon {
            width: 28px;
            height: 28px;
            border-radius: 50%;
            background: var(--action-ranger-green);
            color: #ffffff;
            display: inline-flex;
            align-items: center;
            justify-content: center;
            flex-shrink: 0;
        }

        .header-actions {
            display: flex;
            align-items: center;
            gap: 8px;
            flex-shrink: 0;
        }

        .filter-open-btn {
            border: 1px solid var(--border);
            background: var(--bg-subtle);
            color: var(--text-main);
            border-radius: var(--radius-pill);
            min-height: 44px;
            padding: 6px 12px;
            font-family: inherit;
            font-size: 0.8rem;
            font-weight: 600;
            cursor: pointer;
            display: inline-flex;
            align-items: center;
            gap: 6px;
            transition: background 0.15s ease;
        }

        .filter-open-btn:hover {
            background: var(--border-light);
        }

        .filter-open-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .filter-count-badge {
            background: var(--accent-canyon);
            color: #ffffff;
            font-size: 0.7rem;
            font-weight: 700;
            width: 18px;
            height: 18px;
            border-radius: 50%;
            display: inline-flex;
            align-items: center;
            justify-content: center;
        }

        .map-toggle-btn {
            border: 1px solid var(--border);
            background: var(--bg);
            color: var(--text-main);
            border-radius: var(--radius-pill);
            min-height: 44px;
            padding: 6px 12px;
            font-family: inherit;
            font-size: 0.8rem;
            font-weight: 600;
            cursor: pointer;
            display: inline-flex;
            align-items: center;
            gap: 5px;
            transition: background 0.15s ease;
        }

        .map-toggle-btn:hover {
            background: var(--bg-subtle);
        }

        .map-toggle-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        /* 2. Sleek Active Filters Strip (Under 38px, Calm at Rest) */
        .active-filter-strip {
            background: transparent;
            border-bottom: none;
            padding: 4px 16px 10px;
        }

        .active-filter-inner {
            max-width: 1280px;
            margin: 0 auto;
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 10px;
            overflow-x: auto;
            scrollbar-width: none;
        }

        .active-filter-inner::-webkit-scrollbar {
            display: none;
        }

        .active-tags-row {
            display: flex;
            align-items: center;
            gap: 6px;
            flex-wrap: nowrap;
        }

        @keyframes countPulse {
            0% { opacity: 0.55; }
            100% { opacity: 1; }
        }

        .active-status-label {
            font-size: 0.78rem;
            color: var(--text-muted);
            white-space: nowrap;
            animation: countPulse 180ms cubic-bezier(0.2, 0, 0, 1);
        }

        .active-status-label strong {
            color: var(--text-main);
            font-weight: 600;
        }

        .dismiss-pill {
            background: #ffffff;
            color: var(--action-ranger-green);
            border: 1px solid var(--border-light);
            font-size: 0.72rem;
            font-weight: 600;
            min-height: 44px;
            padding: 2px 12px;
            border-radius: var(--radius-pill);
            display: inline-flex;
            align-items: center;
            gap: 4px;
            cursor: pointer;
            white-space: nowrap;
            transition: background-color 120ms ease, border-color 120ms ease, color 120ms ease, transform 90ms ease;
        }

        .dismiss-pill:hover {
            background: #fee2e2;
            color: #b91c1c;
            border-color: #fca5a5;
        }

        .dismiss-pill:active {
            transform: scale(0.95);
        }

        .reset-link-text {
            border: none;
            background: none;
            color: var(--action-ranger-green);
            text-decoration: underline;
            font-family: inherit;
            font-size: 0.76rem;
            font-weight: 600;
            cursor: pointer;
            white-space: nowrap;
            padding: 0;
        }

        /* 3. Progressive Disclosure Drawer / Overlay (Refinement Tray) */
        .tray-overlay {
            position: fixed;
            inset: 0;
            background: rgba(15, 23, 42, 0.45);
            backdrop-filter: blur(2px);
            display: none;
            align-items: flex-start;
            justify-content: center;
            padding: 16px;
            z-index: 400;
            overflow-y: auto;
        }

        .tray-overlay.open {
            display: flex;
        }

        @keyframes trayFadeSlide {
            from {
                opacity: 0.82;
                transform: translateY(8px);
            }
            to {
                opacity: 1;
                transform: translateY(0);
            }
        }

        .tray-card {
            background: var(--bg);
            border-radius: var(--radius-lg);
            max-width: 620px;
            width: 100%;
            padding: 20px 24px;
            box-shadow: var(--shadow-lg);
            margin: auto;
            display: flex;
            flex-direction: column;
            gap: 16px;
            animation: trayFadeSlide 180ms cubic-bezier(0.2, 0, 0, 1);
            will-change: transform, opacity;
        }

        .tray-top {
            display: flex;
            align-items: center;
            justify-content: space-between;
            border-bottom: 1px solid var(--border-light);
            padding-bottom: 12px;
        }

        .tray-top h3 {
            margin: 0;
            font-size: 1.1rem;
            font-weight: 700;
        }

        .tray-close-btn {
            border: none;
            background: var(--bg-subtle);
            width: 44px;
            height: 44px;
            min-width: 44px;
            min-height: 44px;
            border-radius: 50%;
            display: flex;
            align-items: center;
            justify-content: center;
            font-size: 1.15rem;
            cursor: pointer;
        }

        .tray-close-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .tray-section {
            display: flex;
            flex-direction: column;
            gap: 6px;
        }

        .tray-section-title {
            font-size: 0.74rem;
            font-weight: 700;
            text-transform: uppercase;
            letter-spacing: 0.04em;
            color: var(--text-muted);
        }

        .tray-row {
            display: flex;
            align-items: center;
            gap: 8px;
            flex-wrap: wrap;
        }

        .input-box-styled {
            flex: 1;
            padding: 8px 12px;
            border: 1px solid var(--border);
            border-radius: 8px;
            font-family: inherit;
            font-size: 0.86rem;
            outline: none;
        }

        .input-box-styled:focus {
            border-color: var(--action-ranger-green);
            outline: 2.5px solid var(--cast-iron);
        }

        .select-box-styled {
            padding: 8px 12px;
            border: 1px solid var(--border);
            border-radius: 8px;
            background: var(--bg);
            font-family: inherit;
            font-size: 0.84rem;
            font-weight: 600;
            outline: none;
            cursor: pointer;
        }

        .select-box-styled:focus {
            border-color: var(--action-ranger-green);
            outline: 2.5px solid var(--cast-iron);
        }

        .chip-button {
            border: 1px solid var(--border-light);
            background: var(--bg-subtle);
            color: var(--text-muted);
            border-radius: var(--radius-pill);
            min-height: 44px;
            padding: 5px 12px;
            font-family: inherit;
            font-size: 0.8rem;
            font-weight: 600;
            cursor: pointer;
            display: inline-flex;
            align-items: center;
            gap: 5px;
            transition: background-color 140ms cubic-bezier(0.2, 0, 0, 1), border-color 140ms ease, color 140ms ease, transform 90ms ease;
        }

        .chip-button:hover {
            border-color: var(--border);
            color: var(--text-main);
        }

        .chip-button:active {
            transform: scale(0.96);
        }

        .chip-button.active {
            background: var(--action-ranger-green);
            border-color: var(--action-ranger-green);
            color: #ffffff;
        }

        .chip-button:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .tray-footer {
            display: flex;
            align-items: center;
            justify-content: space-between;
            border-top: 1px solid var(--border-light);
            padding-top: 14px;
            margin-top: 4px;
        }

        .apply-btn {
            border: none;
            background: var(--action-ranger-green);
            color: #ffffff;
            border-radius: 8px;
            padding: 10px 20px;
            font-family: inherit;
            font-size: 0.88rem;
            font-weight: 600;
            cursor: pointer;
            transition: background-color 140ms ease, transform 90ms cubic-bezier(0.2, 0, 0, 1);
        }

        .apply-btn:hover {
            background: var(--action-ranger-hover);
        }

        .apply-btn:active {
            transform: scale(0.98);
        }

        .apply-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        /* 4. Results Container & Compact Cards (Immediate Visibility at Top) */
        .main-container {
            max-width: 1280px;
            margin: 0 auto;
            padding: 14px 16px 50px;
        }

        .map-drawer-panel {
            display: none;
            margin-bottom: 16px;
            border-radius: var(--radius-lg);
            overflow: hidden;
            border: 1px solid var(--border);
            height: 360px;
        }

        .map-drawer-panel.visible {
            display: block;
        }

        #discovery-map {
            width: 100%;
            height: 100%;
        }

        .cards-grid {
            display: grid;
            grid-template-columns: repeat(auto-fill, minmax(330px, 1fr));
            gap: 16px;
        }

        @keyframes cardSettle {
            from {
                opacity: 0.72;
                transform: translateY(4px);
            }
            to {
                opacity: 1;
                transform: translateY(0);
            }
        }

        .project-opportunity-card {
            border: 1.5px solid var(--card-border);
            border-radius: var(--radius-card);
            background: var(--card-surface);
            box-shadow: 0 2px 6px rgba(35, 33, 30, 0.04);
            padding: 0;
            display: flex;
            flex-direction: column;
            justify-content: space-between;
            text-decoration: none;
            color: inherit;
            cursor: pointer;
            transition: transform 140ms cubic-bezier(0.2, 0, 0, 1), border-color 140ms ease, box-shadow 140ms ease;
            min-height: 250px;
            overflow: hidden;
            position: relative;
            animation: cardSettle 180ms cubic-bezier(0.2, 0, 0, 1);
            will-change: transform, opacity;
        }

        .project-opportunity-card:hover {
            transform: translateY(-2px);
            border-color: #CEC8BD;
            box-shadow: 0 6px 16px rgba(35, 33, 30, 0.08);
        }

        .project-opportunity-card:active {
            transform: translateY(0) scale(0.995);
            transition-duration: 80ms;
        }

        .project-opportunity-card:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        /* Zone 1: Top Dispatch Bar */
        .card-dispatch-bar {
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 10px;
            padding: 16px 18px 8px;
            border-bottom: none;
            background: transparent;
            flex-wrap: wrap;
        }

        .dispatch-shape-badge {
            display: inline-flex;
            align-items: center;
            gap: 5px;
            border: 1.25px solid var(--stamp-amber-ink);
            border-radius: 4px;
            background: var(--stamp-amber-fill);
            color: var(--stamp-amber-ink);
            font-family: var(--font-mono);
            font-size: 0.72rem;
            font-weight: 700;
            letter-spacing: 0.04em;
            text-transform: uppercase;
            font-variant-numeric: tabular-nums;
            padding: 3px 8px;
            white-space: nowrap;
            line-height: 1.2;
        }

        .dispatch-shape-badge svg {
            color: var(--stamp-amber-ink);
            flex-shrink: 0;
        }

        .dispatch-stamps-right {
            display: inline-flex;
            align-items: center;
            gap: 6px;
            font-family: var(--font-body);
            font-size: 0.8125rem;
            font-weight: 500;
            color: var(--slate-graphite);
            white-space: nowrap;
        }

        .dispatch-mono-stamp {
            display: inline-block;
        }

        .dispatch-schedule-stamp {
            color: var(--text-main);
            font-weight: 600;
        }

        .dispatch-separator {
            color: var(--border);
            font-weight: normal;
        }

        /* Zone 2: Core Identification Block */
        .card-body-block {
            padding: 4px 18px 10px;
            display: flex;
            flex-direction: column;
            gap: 5px;
        }

        .card-project-title {
            margin: 0;
            font-family: var(--font-title);
            font-size: 1.25rem;
            font-weight: 700;
            letter-spacing: -0.015em;
            line-height: 1.3;
            color: var(--title-espresso);
        }

        .card-title-link {
            color: var(--title-espresso);
            text-decoration: none;
            display: -webkit-box;
            -webkit-line-clamp: 2;
            -webkit-box-orient: vertical;
            overflow: hidden;
            transition: color 0.15s ease;
        }

        .card-title-link:hover {
            color: var(--action-ranger-green);
            text-decoration: underline;
        }

        .card-title-link:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .card-org-attribution {
            display: flex;
            align-items: center;
            gap: 6px;
            font-family: var(--font-body);
            font-size: 0.9375rem;
            color: var(--slate-graphite);
            line-height: 1.35;
            flex-wrap: wrap;
            margin-top: 2px;
        }

        .attribution-org-name {
            font-weight: 700;
            color: var(--cast-iron);
        }

        .verified-badge {
            display: inline-flex;
            align-items: center;
            gap: 3px;
            padding: 1px 6px;
            background: var(--verified-fill);
            border: 1px solid var(--action-primary-border);
            border-radius: 4px;
            color: var(--verified-ink);
            font-family: var(--font-mono);
            font-size: 0.6875rem;
            font-weight: 700;
            letter-spacing: 0.04em;
            text-transform: uppercase;
            line-height: 1.2;
        }

        .verified-icon {
            color: var(--verified-ink);
        }

        .verified-badge svg {
            flex-shrink: 0;
        }

        .card-project-desc {
            margin: 6px 0 0;
            font-family: var(--font-body);
            font-size: 0.9375rem;
            line-height: 1.45;
            color: var(--slate-graphite);
            display: -webkit-box;
            -webkit-line-clamp: 2;
            -webkit-box-orient: vertical;
            overflow: hidden;
        }

        /* Zone 3: Plain-Language Constraint Strip */
        .card-constraints-strip {
            display: flex;
            align-items: center;
            flex-wrap: wrap;
            gap: 6px;
            padding: 0 18px 14px;
        }

        .constraint-stamp {
            display: inline-flex;
            align-items: center;
            gap: 5px;
            background: var(--warm-chalk-chip);
            border: none;
            border-radius: 6px;
            padding: 4px 9px;
            font-family: var(--font-body);
            font-size: 0.8125rem;
            font-weight: 500;
            color: var(--warm-chalk-text);
            white-space: nowrap;
            line-height: 1.2;
        }

        .constraint-stamp svg {
            color: #5C6268;
            flex-shrink: 0;
        }

        /* Zone 4: Action Footer */
        .card-action-footer {
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 12px;
            padding: 12px 18px 16px;
            border-top: none;
            background: var(--footer-surface);
            border-radius: 0 0 12px 12px;
            margin-top: auto;
        }

        .footer-capacity-group {
            display: flex;
            flex-direction: column;
            gap: 2px;
        }

        .capacity-stamp {
            font-family: var(--font-mono);
            font-size: 0.8125rem;
            font-weight: 700;
            font-variant-numeric: tabular-nums;
            letter-spacing: -0.01em;
            color: var(--cast-iron);
        }

        .capacity-stamp.capacity-low {
            color: var(--amber-ochre);
        }

        .recurrence-stamp {
            font-family: var(--font-body);
            font-size: 0.75rem;
            font-weight: 500;
            color: var(--slate-graphite);
        }

        .card-cta-btn {
            min-height: 48px;
            padding: 0 20px;
            display: inline-flex;
            align-items: center;
            justify-content: center;
            background: var(--action-primary);
            color: #FFFFFF;
            font-family: var(--font-body);
            font-size: 0.9375rem;
            font-weight: 700;
            letter-spacing: 0.01em;
            border: 1px solid var(--action-primary-hover);
            border-radius: 8px;
            cursor: pointer;
            text-decoration: none;
            white-space: nowrap;
            box-shadow: 0 1px 3px rgba(74, 37, 69, 0.22);
            transition: background-color 140ms ease, transform 90ms cubic-bezier(0.2, 0, 0, 1), box-shadow 140ms ease;
        }

        .card-cta-btn:hover {
            background: var(--action-primary-hover);
            box-shadow: 0 2px 6px rgba(74, 37, 69, 0.3);
        }

        .card-cta-btn:active {
            transform: scale(0.97);
        }

        .card-cta-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        /* Modal Badges & Legacy Helpers */
        .card-way-badge {
            font-size: 0.72rem;
            font-weight: 700;
            padding: 3px 8px;
            border-radius: 2px;
            white-space: nowrap;
            flex-shrink: 0;
            font-family: var(--font-mono);
            letter-spacing: 0.04em;
            text-transform: uppercase;
        }

        .way-shift {
            background: var(--action-ranger-tint);
            color: var(--action-ranger-green);
            border: 1px solid var(--action-ranger-border);
        }

        .way-walkin {
            background: var(--blue-50);
            color: var(--blue-700);
            border: 1px solid #bfdbfe;
        }

        .way-regional {
            background: var(--amber-50);
            color: var(--amber-800);
            border: 1px solid #fde68a;
        }

        .org-grouped-expander {
            grid-column: 1 / -1;
            background: var(--card-surface);
            border: 1.5px dashed var(--card-border);
            border-radius: 6px;
            padding: 12px 16px;
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 12px;
            font-size: 0.88rem;
            color: var(--cast-iron);
        }

        .org-expand-btn {
            border: 1.5px solid var(--card-border);
            background: var(--canvas-bg);
            color: var(--cast-iron);
            font-family: var(--font-mono);
            font-size: 0.8125rem;
            font-weight: 700;
            letter-spacing: 0.04em;
            text-transform: uppercase;
            border-radius: 6px;
            padding: 6px 14px;
            cursor: pointer;
            transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
        }

        .org-expand-btn:hover {
            background: var(--card-surface);
            border-color: var(--action-ranger-green);
            color: var(--action-ranger-green);
        }

        .org-expand-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .empty-recovery-box {
            grid-column: 1 / -1;
            background: var(--bg);
            border: 1px solid var(--border);
            border-radius: var(--radius-lg);
            padding: 32px 20px;
            text-align: center;
            display: flex;
            flex-direction: column;
            align-items: center;
            gap: 10px;
        }

        .empty-recovery-box h3 {
            margin: 0;
            font-size: 1.15rem;
        }

        .empty-recovery-box p {
            margin: 0;
            color: var(--text-muted);
            max-width: 500px;
            font-size: 0.88rem;
            line-height: 1.5;
        }

        .recovery-actions-row {
            display: flex;
            align-items: center;
            gap: 8px;
            flex-wrap: wrap;
            justify-content: center;
            margin-top: 8px;
        }

        .action-pill-btn {
            border: 1px solid var(--action-ranger-green);
            background: var(--action-ranger-tint);
            color: var(--action-ranger-green);
            border-radius: var(--radius-pill);
            padding: 7px 14px;
            font-family: inherit;
            font-size: 0.82rem;
            font-weight: 600;
            cursor: pointer;
        }

        .action-pill-btn:hover {
            background: var(--action-ranger-green);
            color: #ffffff;
        }

        /* Modal Dialog */
        .modal-overlay {
            position: fixed;
            inset: 0;
            background: rgba(15, 23, 42, 0.55);
            backdrop-filter: blur(2px);
            display: none;
            align-items: center;
            justify-content: center;
            padding: 16px;
            z-index: 500;
        }

        .modal-overlay.open {
            display: flex;
        }

        .modal-card {
            background: var(--card-surface);
            border-radius: var(--radius-card);
            border: 1.5px solid var(--cast-iron);
            max-width: 660px;
            width: 100%;
            max-height: 90vh;
            display: flex;
            flex-direction: column;
            box-shadow: 0 16px 40px rgba(27, 36, 32, 0.28);
            position: relative;
            animation: trayFadeSlide 200ms cubic-bezier(0.2, 0, 0, 1);
            will-change: transform, opacity;
            overflow: hidden;
        }

        /* 1977 NPS Unigrid Header Bar */
        .unigrid-header-bar {
            background: var(--cast-iron);
            color: #FFFFFF;
            padding: 0;
            position: relative;
            flex-shrink: 0;
        }

        .unigrid-header-inner {
            padding: 18px 22px;
        }

        .unigrid-agency-row {
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 12px;
            margin-bottom: 8px;
        }

        .unigrid-agency-line {
            font-family: var(--font-mono);
            font-size: 0.6875rem;
            letter-spacing: 0.08em;
            text-transform: uppercase;
            font-weight: 700;
            color: #DCD7CB;
            display: flex;
            align-items: center;
            gap: 6px;
            flex-wrap: wrap;
        }

        .unigrid-title {
            margin: 0;
            font-family: var(--font-title);
            font-size: 1.35rem;
            font-weight: 700;
            line-height: 1.25;
            color: #FFFFFF;
            letter-spacing: -0.015em;
        }

        .unigrid-dismiss-btn {
            border: 1px solid rgba(220, 215, 203, 0.35);
            background: rgba(255, 255, 255, 0.08);
            color: #FFFFFF;
            width: 32px;
            height: 32px;
            border-radius: 6px;
            display: inline-flex;
            align-items: center;
            justify-content: center;
            cursor: pointer;
            flex-shrink: 0;
            transition: background-color 140ms ease, border-color 140ms ease, transform 90ms ease;
        }

        .unigrid-dismiss-btn:hover {
            background: rgba(255, 255, 255, 0.2);
            border-color: #FFFFFF;
        }

        .unigrid-dismiss-btn:active {
            transform: scale(0.95);
        }

        .unigrid-dismiss-btn:focus-visible {
            outline: 2px solid #FFFFFF;
            outline-offset: 2px;
        }

        .unigrid-badge-strip {
            display: flex;
            align-items: center;
            gap: 6px;
            flex-wrap: wrap;
            margin-top: 10px;
        }

        .unigrid-badge-strip .card-way-badge {
            background: rgba(255, 255, 255, 0.12);
            color: var(--canvas-bg);
            border: 1px solid rgba(255, 255, 255, 0.25);
            font-family: var(--font-mono);
            font-size: 0.7rem;
            letter-spacing: 0.04em;
            padding: 3px 8px;
            border-radius: 3px;
        }

        /* Unigrid Scrollable Body (Field Card White Surface) */
        .unigrid-body {
            padding: 20px 24px;
            overflow-y: auto;
            flex: 1;
            background: var(--card-surface);
            display: flex;
            flex-direction: column;
            gap: 20px;
        }

        .unigrid-summary-matrix {
            display: grid;
            grid-template-columns: repeat(4, 1fr);
            border-top: 1.5px solid var(--cast-iron);
            border-bottom: 1.5px solid var(--cast-iron);
            background: var(--card-surface);
        }

        @media (max-width: 580px) {
            .unigrid-summary-matrix {
                grid-template-columns: repeat(2, 1fr);
            }
        }

        .matrix-tile {
            padding: 10px 12px;
            border-right: 1px solid var(--border);
            display: flex;
            flex-direction: column;
            gap: 3px;
        }

        .matrix-tile:last-child {
            border-right: none;
        }

        @media (max-width: 580px) {
            .matrix-tile:nth-child(2) {
                border-right: none;
            }
            .matrix-tile:nth-child(-n+2) {
                border-bottom: 1px solid var(--border);
            }
        }

        .matrix-tile-label {
            font-family: var(--font-mono);
            font-size: 0.65rem;
            text-transform: uppercase;
            font-weight: 700;
            letter-spacing: 0.05em;
            color: var(--text-muted);
        }

        .matrix-tile-val {
            font-family: var(--font-body);
            font-size: 0.88rem;
            font-weight: 700;
            color: var(--cast-iron);
        }

        .unigrid-section {
            display: flex;
            flex-direction: column;
            gap: 8px;
        }

        .unigrid-section-header {
            display: flex;
            align-items: baseline;
            gap: 8px;
            border-bottom: 1px solid var(--border-light);
            padding-bottom: 4px;
        }

        .unigrid-section-index {
            font-family: var(--font-mono);
            font-size: 0.72rem;
            font-weight: 700;
            color: var(--accent-canyon);
            letter-spacing: 0.04em;
        }

        .unigrid-section-heading {
            margin: 0;
            font-family: var(--font-title);
            font-size: 1rem;
            font-weight: 700;
            color: var(--cast-iron);
            letter-spacing: -0.01em;
        }

        .unigrid-prose {
            margin: 0;
            font-size: 0.9rem;
            line-height: 1.6;
            color: var(--cast-iron);
            white-space: pre-line;
        }

        .unigrid-guidelines-box {
            border: 1px solid var(--border);
            border-radius: var(--radius-md);
            background: var(--footer-surface);
            padding: 12px 14px;
            display: flex;
            flex-direction: column;
            gap: 10px;
        }

        .guidelines-row {
            display: flex;
            align-items: flex-start;
            gap: 10px;
            font-size: 0.85rem;
            line-height: 1.45;
        }

        .guidelines-icon {
            color: var(--action-ranger-green);
            flex-shrink: 0;
            margin-top: 2px;
        }

        .unigrid-volunteer-intro {
            margin: 0;
            font-size: 0.86rem;
            color: var(--text-muted);
        }

        /* 1977 NPS Unigrid Hatched Footer */
        .unigrid-hatched-footer {
            border-top: 1px solid var(--border);
            background: var(--footer-surface);
            flex-shrink: 0;
            position: relative;
        }

        .unigrid-hatch-pattern {
            height: 14px;
            width: 100%;
            background: repeating-linear-gradient(
                -45deg,
                var(--cast-iron) 0px,
                var(--cast-iron) 1.5px,
                transparent 1.5px,
                transparent 7px
            );
            opacity: 0.28;
            border-bottom: 1px solid var(--border);
        }

        .unigrid-footer-inner {
            padding: 10px 22px;
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 12px;
            font-family: var(--font-mono);
            font-size: 0.7rem;
            letter-spacing: 0.05em;
            color: var(--text-muted);
            text-transform: uppercase;
        }

        .unigrid-footer-close-btn {
            border: 1px solid var(--border);
            background: var(--card-surface);
            color: var(--cast-iron);
            border-radius: 4px;
            padding: 4px 12px;
            font-family: var(--font-mono);
            font-size: 0.72rem;
            font-weight: 700;
            letter-spacing: 0.04em;
            text-transform: uppercase;
            cursor: pointer;
            transition: background-color 140ms ease, border-color 140ms ease;
        }

        .unigrid-footer-close-btn:hover {
            background: var(--border-light);
            border-color: var(--cast-iron);
        }

        .unigrid-footer-close-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .shift-action-card {
            border: 1px solid var(--border);
            border-radius: var(--radius-md);
            padding: 14px 16px;
            margin-top: 8px;
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: 14px;
            background: #ffffff;
            box-shadow: 0 1px 3px rgba(27, 36, 32, 0.04);
        }

        .primary-action-btn {
            min-height: 40px;
            border: none;
            background: var(--action-ranger-green);
            color: #ffffff;
            border-radius: 6px;
            padding: 8px 18px;
            font-family: var(--font-body);
            font-size: 0.86rem;
            font-weight: 700;
            letter-spacing: 0.01em;
            cursor: pointer;
            white-space: nowrap;
            box-shadow: 0 1px 3px rgba(31, 84, 62, 0.2);
            transition: background-color 140ms ease, transform 90ms cubic-bezier(0.2, 0, 0, 1), box-shadow 140ms ease;
        }

        .primary-action-btn:hover {
            background: var(--action-ranger-hover);
            box-shadow: 0 2px 5px rgba(31, 84, 62, 0.28);
        }

        .primary-action-btn:active {
            transform: scale(0.96);
        }

        .primary-action-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        @keyframes drawerSlideSettle {
            from {
                opacity: 0;
                transform: translateY(-6px);
            }
            to {
                opacity: 1;
                transform: translateY(0);
            }
        }

        @keyframes confirmSettle {
            from {
                opacity: 0;
                transform: scale(0.98);
            }
            to {
                opacity: 1;
                transform: scale(1);
            }
        }

        .signup-drawer {
            margin-top: 10px;
            padding: 16px;
            background: var(--footer-surface);
            border: 1px solid var(--border);
            border-radius: var(--radius-md);
            animation: drawerSlideSettle 160ms cubic-bezier(0.2, 0, 0, 1);
            will-change: transform, opacity;
        }

        .signup-drawer-title {
            margin: 0 0 3px;
            font-family: var(--font-title);
            font-size: 0.96rem;
            font-weight: 700;
            color: var(--cast-iron);
        }

        .signup-drawer-desc {
            margin: 0 0 12px;
            font-size: 0.82rem;
            color: var(--text-muted);
            line-height: 1.4;
        }

        .signup-form-grid {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: 10px;
            margin-bottom: 12px;
        }

        @media (max-width: 500px) {
            .signup-form-grid {
                grid-template-columns: 1fr;
            }
        }

        .signup-input-group label {
            display: block;
            font-family: var(--font-mono);
            font-size: 0.6875rem;
            font-weight: 700;
            letter-spacing: 0.04em;
            text-transform: uppercase;
            color: var(--text-muted);
            margin-bottom: 3px;
        }

        .signup-input {
            width: 100%;
            padding: 8px 10px;
            background: #FFFFFF;
            border: 1px solid var(--border);
            border-radius: 6px;
            font-family: inherit;
            font-size: 0.84rem;
            color: var(--cast-iron);
            outline: none;
            transition: border-color 140ms ease, box-shadow 140ms ease;
        }

        .signup-input:focus {
            border-color: var(--action-ranger-green);
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 1px;
        }

        .signup-submit-btn {
            border: none;
            background: var(--action-ranger-green);
            color: #FFFFFF;
            border-radius: 6px;
            padding: 9px 18px;
            font-family: var(--font-body);
            font-size: 0.86rem;
            font-weight: 700;
            letter-spacing: 0.01em;
            cursor: pointer;
            box-shadow: 0 1px 3px rgba(31, 84, 62, 0.2);
            transition: background-color 140ms ease, transform 90ms cubic-bezier(0.2, 0, 0, 1);
        }

        .signup-submit-btn:hover {
            background: var(--action-ranger-hover);
        }

        .signup-submit-btn:active {
            transform: scale(0.97);
        }

        .signup-submit-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .genuine-confirmed-box {
            padding: 16px 18px;
            background: #FFFFFF;
            border: 1.5px solid var(--border);
            border-left: 4px solid var(--action-ranger-green);
            border-radius: var(--radius-md);
            box-shadow: 0 2px 6px rgba(27, 36, 32, 0.05);
            animation: confirmSettle 180ms cubic-bezier(0.2, 0, 0, 1);
            will-change: transform, opacity;
        }

        .confirmed-header-line {
            display: flex;
            align-items: center;
            gap: 7px;
            font-family: var(--font-title);
            font-size: 1rem;
            font-weight: 700;
            color: var(--cast-iron);
            margin-bottom: 6px;
        }

        .confirmed-header-icon {
            color: var(--action-ranger-green);
            flex-shrink: 0;
        }

        .confirmed-details-body {
            margin: 0;
            font-size: 0.86rem;
            line-height: 1.5;
            color: var(--cast-iron);
        }

        .confirmed-actions-row {
            display: flex;
            align-items: center;
            gap: 10px;
            margin-top: 12px;
            flex-wrap: wrap;
        }

        .confirmed-link-btn {
            border: 1px solid var(--action-ranger-green);
            background: var(--action-ranger-green);
            color: #FFFFFF;
            border-radius: 6px;
            padding: 7px 14px;
            font-size: 0.8rem;
            font-weight: 700;
            text-decoration: none;
            display: inline-flex;
            align-items: center;
            gap: 6px;
            box-shadow: 0 1px 3px rgba(31, 84, 62, 0.2);
            transition: background-color 140ms ease, transform 90ms ease;
        }

        .confirmed-link-btn:hover {
            background: var(--action-ranger-hover);
            border-color: var(--action-ranger-hover);
        }

        .confirmed-link-btn:active {
            transform: scale(0.97);
        }

        .confirmed-link-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        .unvolunteer-btn {
            border: 1px solid var(--border);
            background: transparent;
            color: var(--text-muted);
            border-radius: 6px;
            padding: 7px 12px;
            font-family: inherit;
            font-size: 0.78rem;
            font-weight: 600;
            cursor: pointer;
            transition: background-color 140ms ease, color 140ms ease, border-color 140ms ease, transform 90ms ease;
        }

        .unvolunteer-btn:hover {
            background: var(--border-light);
            color: var(--cast-iron);
            border-color: var(--cast-iron);
        }

        .unvolunteer-btn:active {
            transform: scale(0.97);
        }

        .unvolunteer-btn:focus-visible {
            outline: 2.5px solid var(--cast-iron);
            outline-offset: 2px;
        }

        /* 5. Perceptual UI Micro-Transitions & Accessibility Continuity */
        @media (prefers-reduced-motion: reduce) {
            *, *::before, *::after {
                animation-duration: 0.01ms !important;
                animation-iteration-count: 1 !important;
                transition-duration: 0.01ms !important;
                scroll-behavior: auto !important;
            }
        }
    </style>
</head>
<body>
    <a href="#main-content" class="skip-link">Skip to content</a>

    <!-- 1. Sleek Resting Header (Under 60px Height on Mobile) -->
    <header class="site-header">
        <div class="header-content">
            <a href="/" class="brand-link" aria-label="Volunteer Monster Home">
                <span class="brand-badge">VM</span>
                <span>Volunteer Monster</span>
            </a>

            <!-- Tap Capsule to Open Refinement Tray -->
            <button type="button" class="search-capsule-trigger" data-action="open-refine-tray" aria-label="Search and filter options">
                <div style="min-width: 0;">
                    <div id="capsule-label" class="capsule-main-text">950 S Birch St, Glendale, CO (25 mi)</div>
                    <div id="capsule-sub" class="capsule-sub-text">Any dates · All ways to help</div>
                </div>
                <span class="capsule-icon" aria-hidden="true">
                    <svg viewBox="0 0 32 32" xmlns="http://www.w3.org/2000/svg" style="display: block; fill: none; height: 12px; width: 12px; stroke: #ffffff; stroke-width: 3.5; stroke-linecap: round; overflow: visible;">
                        <path d="M13 24a11 11 0 1 0 0-22 11 11 0 0 0 0 22zm8-3 9 9"></path>
                    </svg>
                </span>
            </button>

            <div class="header-actions">
                <button type="button" class="filter-open-btn" data-action="open-refine-tray" aria-label="Open filter options">
                    <span>Filters</span>
                    <span id="header-filter-count" class="filter-count-badge" style="display: none;">0</span>
                </button>
                <button type="button" id="map-toggle-btn" class="map-toggle-btn" data-action="toggle-map" aria-expanded="false" aria-controls="map-drawer">
                    <span id="map-toggle-label">Map</span>
                </button>
            </div>
        </div>
    </header>

    <!-- 2. Calm Active Filter Summary Strip (Under 38px, Disclosed When Filtered) -->
    <div class="active-filter-strip">
        <div class="active-filter-inner">
            <div id="active-tags-container" class="active-tags-row">
                <span id="active-status-text" class="active-status-label">Showing <strong>0 opportunities</strong></span>
            </div>
            <button type="button" id="clear-filters-btn" class="reset-link-text" data-action="reset-filters" style="display: none;">Clear all</button>
        </div>
    </div>

    <!-- Hidden Search Form for Spec & Backend Parity -->
    <form id="discovery-search-form" style="display: none;">
        <span id="status-summary"></span>
    </form>

    <!-- TODO: Clicking search on mobile does not allow viewing all filters and search options. Revisit mobile scroll height, tray overflow, and keyboard spacing later. -->
    <!-- 3. Progressive Disclosure Refinement Tray (Opened on Demand) -->
    <div id="refine-tray" class="tray-overlay">
        <div class="tray-card" role="dialog" aria-modal="true" aria-labelledby="tray-title">
            <div class="tray-top">
                <h3 id="tray-title">Filters &amp; Search</h3>
                <button type="button" class="tray-close-btn" data-action="close-refine-tray" aria-label="Close filters">&times;</button>
            </div>

            <!-- Section 1: Where & Distance -->
            <div class="tray-section">
                <label for="where-input" class="tray-section-title">Where</label>
                <div class="tray-row">
                    <input
                        type="text"
                        id="where-input"
                        name="where"
                        class="input-box-styled"
                        value="950 S Birch St, Glendale, CO"
                        placeholder="Address, city, or ZIP"
                        autocomplete="off"
                    />
                    <button type="button" class="chip-button" data-action="use-current-location" title="Use my current location">
                        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" style="margin-right: 4px;"><path d="M20 10c0 6-8 12-8 12s-8-6-8-12a8 8 0 0 1 16 0Z"></path><circle cx="12" cy="10" r="3"></circle></svg>Near me
                    </button>
                    <select id="radius-select" name="radiusMiles" class="select-box-styled" aria-label="Search radius in miles">
                        <option value="5">5 mi</option>
                        <option value="10">10 mi</option>
                        <option value="15">15 mi</option>
                        <option value="25" selected>25 mi</option>
                        <option value="50">50 mi</option>
                        <option value="100">100 mi</option>
                    </select>
                </div>
            </div>

            <!-- Section 2: When -->
            <div class="tray-section">
                <label for="when-select" class="tray-section-title">When</label>
                <select id="when-select" name="when" class="select-box-styled" style="width: 100%;">
                    <option value="any" selected>Any dates</option>
                    <option value="weekend">This weekend</option>
                    <option value="next7">Next 7 days</option>
                    <option value="month">This month</option>
                </select>
            </div>

            <!-- Section 3: Way to Help (UX-004) -->
            <div class="tray-section">
                <span class="tray-section-title">Way to Help</span>
                <div class="tray-row" role="group" aria-label="Ways to help">
                    <button type="button" class="chip-button active" data-way="all">
                        All Ways
                    </button>
                    <button type="button" class="chip-button" data-way="shifts">
                        In-Person Shifts
                    </button>
                    <button type="button" class="chip-button" data-way="walkin">
                        Walk-In &amp; Flexible
                    </button>
                    <button type="button" class="chip-button" data-way="donations">
                        Donation Drives
                    </button>
                    <button type="button" class="chip-button" data-way="remote">
                        Help from Home
                    </button>
                </div>
            </div>

            <!-- Section 4: Causes (UX-015) -->
            <div class="tray-section">
                <span class="tray-section-title">Cause</span>
                <div id="interest-tag-strip" class="tray-row" role="group" aria-label="Causes">
                    <button type="button" class="chip-button active interest-item" data-interest="All Causes">
                        All Causes
                    </button>
                    <button type="button" class="chip-button interest-item" data-interest="Food & Hunger">
                        Food &amp; Hunger
                    </button>
                    <button type="button" class="chip-button interest-item" data-interest="Civic Clean-Up">
                        Civic Clean-Up
                    </button>
                    <button type="button" class="chip-button interest-item" data-interest="Traveler & Shelter Outreach">
                        Traveler &amp; Shelter Outreach
                    </button>
                    <button type="button" class="chip-button interest-item" data-interest="Environment & Trails">
                        Environment &amp; Trails
                    </button>
                    <button type="button" class="chip-button interest-item" data-interest="Family Support">
                        Family Support
                    </button>
                </div>
            </div>

            <!-- Section 5: Keyword & Opportunity Type -->
            <div class="tray-section">
                <label for="interest-input" class="tray-section-title">Keyword or Specific Cause</label>
                <input
                    type="text"
                    id="interest-input"
                    name="interest"
                    class="input-box-styled"
                    placeholder="Search titles, tags, or partner names"
                />
            </div>

            <div class="tray-section">
                <span class="tray-section-title">Opportunity View &amp; Sort</span>
                <div class="tray-row">
                    <div class="queue-segmented-tabs" role="tablist" aria-label="Opportunity queues" style="display: inline-flex; gap: 4px;">
                        <button type="button" id="tab-shifts" class="chip-button active" role="tab" aria-selected="true" aria-controls="scheduled-shifts-queue" data-action="switch-queue" data-queue="shifts">
                            Scheduled Shifts (<span id="shifts-count">0</span>)
                        </button>
                        <button type="button" id="tab-related" class="chip-button" role="tab" aria-selected="false" aria-controls="related-opportunities-queue" data-action="switch-queue" data-queue="related">
                            Related: Open Door &amp; Regional Nearby (<span id="related-count">0</span>)
                        </button>
                    </div>

                    <select id="sort-select" class="select-box-styled" aria-label="Sort volunteer opportunities">
                        <option value="nearest" selected>Nearest (Location)</option>
                        <option value="soonest">Soonest (Shift Date)</option>
                    </select>
                </div>
            </div>

            <div class="tray-footer">
                <button type="button" class="reset-link-text" data-action="reset-filters">Reset all</button>
                <button type="button" class="apply-btn" data-action="apply-search">Show Results</button>
            </div>
        </div>
    </div>

    <!-- 4. Results Area (Cards Start Immediately Above the Fold) -->
    <main id="main-content" class="main-container" data-server-query="${query != null ? query : ""}" data-server-location="${location != null ? location : ""}" data-server-type="${type != null ? type : ""}" data-search-url="/projects/search-by-location" data-nominatim-url="https://nominatim.openstreetmap.org/search">
        <!-- Interactive Map Drawer -->
        <div id="map-drawer" class="map-drawer-panel">
            <div id="discovery-map"></div>
        </div>

        <div id="discovery-results-shell">
            <!-- Scheduled Shifts Queue -->
            <section id="scheduled-shifts-queue" aria-label="Scheduled Shift Opportunities">
                <div id="shifts-grid" class="cards-grid"></div>

                <!-- Related Opportunities Preview Section -->
                <div id="related-preview-section" style="margin-top: 32px; padding-top: 20px; border-top: 1px solid var(--border-light);">
                    <div style="margin-bottom: 12px;">
                        <h2 style="margin: 0; font-size: 1.1rem; font-weight: 700;">Also in your area: Walk-in &amp; Regional ways to help</h2>
                        <p style="margin: 2px 0 0; font-size: 0.82rem; color: var(--text-muted);">Drop-in pantries and flexible responder rosters.</p>
                    </div>
                    <div id="related-preview-grid" class="cards-grid"></div>
                </div>
            </section>

            <!-- Dedicated Open Door Queue -->
            <section id="related-opportunities-queue" style="display: none;" aria-label="Open Door and Regional Opportunities">
                <div id="related-grid" class="cards-grid"></div>
            </section>
        </div>
    </main>

    <!-- Project Detail & Honest Commitment Modal Dialog (1977 NPS Unigrid System) -->
    <div id="project-modal" class="modal-overlay">
        <div class="modal-card unigrid-card" role="dialog" aria-modal="true" aria-labelledby="modal-title" aria-describedby="modal-description">
            <!-- 1977 NPS Unigrid Header Bar -->
            <div class="unigrid-header-bar">
                <div class="unigrid-header-inner">
                    <div class="unigrid-agency-row">
                        <div class="unigrid-agency-line">
                            <span class="unigrid-agency-tag">VOLUNTEER.MONSTER</span>
                            <span class="unigrid-bullet" aria-hidden="true">&middot;</span>
                            <span id="modal-org-subtitle" class="unigrid-authority-tag">COMMUNITY PARTNER</span>
                        </div>
                        <button type="button" class="unigrid-dismiss-btn" data-action="close-modal" aria-label="Close dialog">
                            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                                <line x1="18" y1="6" x2="6" y2="18"></line>
                                <line x1="6" y1="6" x2="18" y2="18"></line>
                            </svg>
                        </button>
                    </div>
                    <h3 id="modal-title" class="unigrid-title"></h3>
                    <div id="modal-badges" class="unigrid-badge-strip"></div>
                </div>
            </div>

            <!-- Scrollable Content Body on Field Card White -->
            <div class="unigrid-body">
                <!-- Modular Unigrid Matrix (Key Participation Constraints) -->
                <div id="modal-summary-grid" class="unigrid-summary-matrix"></div>

                <section class="unigrid-section" aria-labelledby="heading-about-project">
                    <div class="unigrid-section-header">
                        <span class="unigrid-section-index">01</span>
                        <h4 id="heading-about-project" class="unigrid-section-heading">About this Project</h4>
                    </div>
                    <p id="modal-description" class="unigrid-prose"></p>
                </section>

                <section class="unigrid-section" aria-labelledby="heading-logistics">
                    <div class="unigrid-section-header">
                        <span class="unigrid-section-index">02</span>
                        <h4 id="heading-logistics" class="unigrid-section-heading">Location &amp; Field Guidelines</h4>
                    </div>
                    <div id="modal-logistics-content" class="unigrid-guidelines-box"></div>
                </section>

                <section class="unigrid-section" aria-labelledby="heading-volunteer-opps">
                    <div class="unigrid-section-header">
                        <span class="unigrid-section-index">03</span>
                        <h4 id="heading-volunteer-opps" class="unigrid-section-heading">Ways to Volunteer</h4>
                    </div>
                    <p id="modal-volunteer-intro" class="unigrid-volunteer-intro"></p>
                    <div id="modal-shifts-container"></div>
                </section>
            </div>

            <!-- 1977 NPS Unigrid Hatched Footer -->
            <div class="unigrid-hatched-footer">
                <div class="unigrid-hatch-pattern" aria-hidden="true"></div>
                <div class="unigrid-footer-inner">
                    <span class="unigrid-footer-stamp">VOLUNTEER.MONSTER</span>
                    <button type="button" class="unigrid-footer-close-btn" data-action="close-modal">Close</button>
                </div>
            </div>
        </div>
    </div>

    <script
        src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"
        integrity="sha256-20nQCchB9co0qIjJZRGuk2/Z9VM+kNiyxNV1lvTlZBo="
        crossorigin=""
    ></script>
    <script src="/js/projects.js" defer></script>
</body>
</html>

@endif
