package dev.saned.assistant.ui

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import dev.saned.assistant.SettingsStore

@SuppressLint("SetJavaScriptEnabled")
internal fun MainActivity.buildZoneTabView(): FrameLayout {
    val root = FrameLayout(this).apply {
        visibility = View.GONE
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    val initLat = try { SettingsStore.getFakeLat(this).takeIf { it != 0.0 } ?: 24.7136 } catch (_: Throwable) { 24.7136 }
    val initLng = try { SettingsStore.getFakeLng(this).takeIf { it != 0.0 } ?: 46.6753 } catch (_: Throwable) { 46.6753 }
    val mapLang = if (SettingsStore.getAppLanguage(this) == "ar") "ar" else "en"

    zoneMapWebView = WebView(this).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webChromeClient = WebChromeClient()
        webViewClient = WebViewClient()
        addJavascriptInterface(WebAppInterface(), "AndroidBridge")
    }

    val html = """
        <!DOCTYPE html>
        <html lang="$mapLang">
        <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
            <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
            <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
            <script src="https://unpkg.com/leaflet-rotate@0.6.2/dist/leaflet-rotate.js"></script>
            <style>
                html, body, #zmap {
                    margin: 0;
                    padding: 0;
                    width: 100%;
                    height: 100%;
                    background: #0f172a;
                    overflow: hidden;
                    touch-action: none;
                }
                .leaflet-control-attribution { display: none !important; }
                .leaflet-top.leaflet-left { top: 96px !important; }
                .jdrv-zone-top {
                    position: fixed;
                    top: 10px;
                    left: 10px;
                    right: 10px;
                    z-index: 9999;
                    display: flex;
                    flex-direction: column;
                    gap: 6px;
                    pointer-events: none;
                }
                .jdrv-zone-row {
                    display: flex;
                    gap: 6px;
                    justify-content: center;
                    pointer-events: auto;
                }
                .jdrv-zbtn {
                    border: none;
                    border-radius: 18px;
                    padding: 7px 14px;
                    font-size: 12.5px;
                    font-weight: 700;
                    background: rgba(15, 23, 42, 0.88);
                    color: #e2e8f0;
                    box-shadow: 0 2px 10px rgba(0, 0, 0, 0.35);
                }
                .jdrv-zbtn.act-mode { background: #7c3aed; color: #fff; }
                .jdrv-zbtn.act-pick { background: #10b981; color: #fff; }
                .jdrv-zbtn.act-drop { background: #3b82f6; color: #fff; }
                .jdrv-fab {
                    position: fixed;
                    right: 12px;
                    bottom: 126px;
                    z-index: 9999;
                    width: 44px;
                    height: 44px;
                    border-radius: 22px;
                    border: none;
                    background: rgba(15, 23, 42, 0.9);
                    color: #fff;
                    font-size: 18px;
                    box-shadow: 0 4px 12px rgba(0, 0, 0, 0.4);
                }
                .jdrv-zone-bot {
                    position: fixed;
                    bottom: 12px;
                    left: 10px;
                    right: 10px;
                    z-index: 9999;
                    background: rgba(15, 23, 42, 0.93);
                    color: #f8fafc;
                    border-radius: 16px;
                    padding: 10px 12px;
                    font-family: sans-serif;
                    box-shadow: 0 6px 20px rgba(0, 0, 0, 0.45);
                }
                .jdrv-zhead {
                    display: flex;
                    align-items: center;
                    justify-content: space-between;
                    gap: 8px;
                    margin-bottom: 4px;
                    font-size: 13px;
                    font-weight: 700;
                }
                .jdrv-zsub {
                    font-size: 11px;
                    color: #94a3b8;
                    margin-bottom: 8px;
                }
                .jdrv-zacts {
                    display: flex;
                    gap: 6px;
                }
                .jdrv-zacts button {
                    flex: 1;
                    border: none;
                    border-radius: 11px;
                    padding: 9px 6px;
                    font-size: 12.5px;
                    font-weight: 700;
                    color: #fff;
                }
            </style>
        </head>
        <body>
            <div id="zmap"></div>
            <div class="jdrv-zone-top">
                <div class="jdrv-zone-row">
                    <button id="jz-m-dist" class="jdrv-zbtn"></button>
                    <button id="jz-m-zone" class="jdrv-zbtn"></button>
                    <button id="jz-m-both" class="jdrv-zbtn"></button>
                </div>
                <div class="jdrv-zone-row">
                    <button id="jz-t-pick" class="jdrv-zbtn"></button>
                    <button id="jz-t-drop" class="jdrv-zbtn"></button>
                </div>
            </div>
            <button id="jz-center" class="jdrv-fab" title="Center">📍</button>
            <div class="jdrv-zone-bot">
                <div class="jdrv-zhead">
                    <span id="jz-lbl"></span>
                    <input id="jz-toggle" type="checkbox" style="width:20px;height:20px;accent-color:#10b981;" />
                </div>
                <div id="jz-hint" class="jdrv-zsub"></div>
                <div class="jdrv-zacts">
                    <button id="jz-draw" style="background:#0284c7;"></button>
                    <button id="jz-save" style="background:#10b981;"></button>
                    <button id="jz-undo" style="background:#64748b;"></button>
                    <button id="jz-clr" style="background:#ef4444;"></button>
                </div>
            </div>

            <script>
                var initLat = $initLat;
                var initLng = $initLng;
                var map = L.map('zmap', {
                    center: [initLat, initLng],
                    zoom: 13,
                    zoomControl: true,
                    rotate: true,
                    touchRotate: true,
                    rotateControl: { closeOnZeroBearing: true, visualizePitch: false },
                    bearing: 0
                });

                L.tileLayer('https://mt{s}.google.com/vt/lyrs=m&hl=$mapLang&x={x}&y={y}&z={z}', {
                    subdomains: ['0', '1', '2', '3'],
                    updateWhenIdle: false,
                    updateWhenZooming: true,
                    keepBuffer: 4,
                    maxZoom: 20
                }).addTo(map);

                window.invalidateZoneMapSize = function() {
                    setTimeout(function() { try { map.invalidateSize(); } catch (e) {} }, 60);
                    setTimeout(function() { try { map.invalidateSize(); } catch (e) {} }, 250);
                };

                var centerMarker = L.circleMarker([initLat, initLng], {
                    radius: 7,
                    color: '#ffffff',
                    weight: 2,
                    fillColor: '#38bdf8',
                    fillOpacity: 1
                }).addTo(map);

                var zState = { mode: 'DISTANCE', pickupEnabled: false, dropoffEnabled: false, pickupPolygons: [], dropoffPolygons: [], isAr: true };
                try {
                    if (window.AndroidBridge && window.AndroidBridge.getZoneStateJson) {
                        var parsed = JSON.parse(window.AndroidBridge.getZoneStateJson());
                        if (parsed) zState = parsed;
                    }
                } catch (e) {}

                var activeZone = 'dropoff';
                var isDrawing = false;
                var draftPts = [];
                var draftLayer = null;
                var savedLayers = [];

                function renderSavedPolys() {
                    savedLayers.forEach(function(l) { try { map.removeLayer(l); } catch (e) {} });
                    savedLayers = [];
                    (zState.pickupPolygons || []).forEach(function(poly) {
                        if (poly.length >= 3) {
                            savedLayers.push(L.polygon(poly, { color: '#10b981', fillColor: '#10b981', fillOpacity: 0.24, weight: 2.5 }).addTo(map));
                        }
                    });
                    (zState.dropoffPolygons || []).forEach(function(poly) {
                        if (poly.length >= 3) {
                            savedLayers.push(L.polygon(poly, { color: '#3b82f6', fillColor: '#3b82f6', fillOpacity: 0.24, weight: 2.5 }).addTo(map));
                        }
                    });
                }

                function renderDraft() {
                    if (draftLayer) { try { map.removeLayer(draftLayer); } catch (e) {} draftLayer = null; }
                    if (draftPts.length >= 2) {
                        var col = activeZone === 'pickup' ? '#10b981' : '#3b82f6';
                        draftLayer = draftPts.length >= 3
                            ? L.polygon(draftPts, { color: col, dashArray: '6,5', fillColor: col, fillOpacity: 0.2, weight: 2.5 }).addTo(map)
                            : L.polyline(draftPts, { color: col, dashArray: '6,5', weight: 2.5 }).addTo(map);
                    }
                }

                function refreshUI() {
                    var ar = !!zState.isAr;
                    document.getElementById('jz-m-dist').textContent = ar ? 'أرقام' : 'Numbers';
                    document.getElementById('jz-m-zone').textContent = ar ? 'رسم زون' : 'Zone';
                    document.getElementById('jz-m-both').textContent = ar ? 'الاثنين معاً' : 'Both';
                    document.getElementById('jz-m-dist').className = 'jdrv-zbtn' + (zState.mode === 'DISTANCE' ? ' act-mode' : '');
                    document.getElementById('jz-m-zone').className = 'jdrv-zbtn' + (zState.mode === 'ZONE' ? ' act-mode' : '');
                    document.getElementById('jz-m-both').className = 'jdrv-zbtn' + (zState.mode === 'BOTH' ? ' act-mode' : '');

                    var pCnt = (zState.pickupPolygons || []).length;
                    var dCnt = (zState.dropoffPolygons || []).length;
                    document.getElementById('jz-t-pick').textContent = (ar ? 'الاستلام' : 'Pickup') + ' (' + pCnt + ')';
                    document.getElementById('jz-t-drop').textContent = (ar ? 'التوصيل' : 'Dropoff') + ' (' + dCnt + ')';
                    document.getElementById('jz-t-pick').className = 'jdrv-zbtn' + (activeZone === 'pickup' ? ' act-pick' : '');
                    document.getElementById('jz-t-drop').className = 'jdrv-zbtn' + (activeZone === 'dropoff' ? ' act-drop' : '');

                    var lbl = document.getElementById('jz-lbl');
                    var tog = document.getElementById('jz-toggle');
                    if (activeZone === 'pickup') {
                        lbl.textContent = ar ? 'قبول الاستلام داخل مناطقي فقط' : 'Only pick up inside my areas';
                        tog.checked = !!zState.pickupEnabled;
                    } else {
                        lbl.textContent = ar ? 'قبول التوصيل داخل مناطقي فقط' : 'Only deliver inside my areas';
                        tog.checked = !!zState.dropoffEnabled;
                    }

                    document.getElementById('jz-hint').textContent = isDrawing
                        ? (ar ? 'اسحب بإصبعك لرسم المنطقة أو انقر لإضافة نقاط ثم اضغط حفظ' : 'Drag to lasso an area or tap to place points, then tap Save')
                        : (ar ? 'اختر الوضع (أرقام / رسم زون / الاثنين معاً) ثم ارسم منطقتك' : 'Choose mode (Numbers / Zone / Both), then draw your area');

                    var drawBtn = document.getElementById('jz-draw');
                    drawBtn.style.background = isDrawing ? '#f59e0b' : '#0284c7';
                    drawBtn.textContent = isDrawing ? (ar ? '✋ جارٍ الرسم' : '✋ Drawing') : (ar ? '✏️ رسم' : '✏️ Draw');
                    document.getElementById('jz-save').textContent = ar ? '✓ حفظ' : '✓ Save';
                    document.getElementById('jz-undo').textContent = ar ? '↶ تراجع' : '↶ Undo';
                    document.getElementById('jz-clr').textContent = ar ? '🗑 مسح' : '🗑 Clear';
                    renderSavedPolys();
                }

                function setMode(m) {
                    zState.mode = m;
                    if (window.AndroidBridge && window.AndroidBridge.setZoneFilterMode) window.AndroidBridge.setZoneFilterMode(m);
                    refreshUI();
                }

                document.getElementById('jz-m-dist').onclick = function() { setMode('DISTANCE'); };
                document.getElementById('jz-m-zone').onclick = function() { setMode('ZONE'); };
                document.getElementById('jz-m-both').onclick = function() { setMode('BOTH'); };
                document.getElementById('jz-t-pick').onclick = function() { activeZone = 'pickup'; draftPts = []; renderDraft(); refreshUI(); };
                document.getElementById('jz-t-drop').onclick = function() { activeZone = 'dropoff'; draftPts = []; renderDraft(); refreshUI(); };
                document.getElementById('jz-center').onclick = function() { map.setView([initLat, initLng], 13); centerMarker.setLatLng([initLat, initLng]); };

                document.getElementById('jz-toggle').onchange = function(ev) {
                    var en = !!ev.target.checked;
                    if (activeZone === 'pickup') {
                        zState.pickupEnabled = en;
                        if (window.AndroidBridge && window.AndroidBridge.setZonePickupEnabled) window.AndroidBridge.setZonePickupEnabled(en);
                    } else {
                        zState.dropoffEnabled = en;
                        if (window.AndroidBridge && window.AndroidBridge.setZoneDropoffEnabled) window.AndroidBridge.setZoneDropoffEnabled(en);
                    }
                };

                document.getElementById('jz-draw').onclick = function() {
                    isDrawing = !isDrawing;
                    if (isDrawing) {
                        draftPts = [];
                        renderDraft();
                        try { map.dragging.disable(); } catch (e) {}
                    } else {
                        try { map.dragging.enable(); } catch (e) {}
                    }
                    refreshUI();
                };

                document.getElementById('jz-undo').onclick = function() {
                    if (draftPts.length > 0) { draftPts.pop(); renderDraft(); }
                };

                document.getElementById('jz-save').onclick = function() {
                    if (draftPts.length >= 3) {
                        if (activeZone === 'pickup') {
                            zState.pickupPolygons = (zState.pickupPolygons || []).concat([draftPts.slice()]);
                            if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) {
                                window.AndroidBridge.saveZonePolygons('pickup', JSON.stringify(zState.pickupPolygons));
                            }
                        } else {
                            zState.dropoffPolygons = (zState.dropoffPolygons || []).concat([draftPts.slice()]);
                            if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) {
                                window.AndroidBridge.saveZonePolygons('dropoff', JSON.stringify(zState.dropoffPolygons));
                            }
                        }
                        draftPts = [];
                        renderDraft();
                    }
                    isDrawing = false;
                    try { map.dragging.enable(); } catch (e) {}
                    refreshUI();
                };

                document.getElementById('jz-clr').onclick = function() {
                    draftPts = [];
                    renderDraft();
                    if (activeZone === 'pickup') {
                        zState.pickupPolygons = [];
                        if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) window.AndroidBridge.saveZonePolygons('pickup', '[]');
                    } else {
                        zState.dropoffPolygons = [];
                        if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) window.AndroidBridge.saveZonePolygons('dropoff', '[]');
                    }
                    refreshUI();
                };

                map.on('click', function(e) {
                    if (!isDrawing) return;
                    draftPts.push([e.latlng.lat, e.latlng.lng]);
                    renderDraft();
                });

                var lassoDown = false;
                var mc = map.getContainer();
                mc.addEventListener('touchstart', function() { if (isDrawing) lassoDown = true; }, { passive: true });
                mc.addEventListener('touchmove', function(ev) {
                    if (!isDrawing || !lassoDown || !ev.touches || !ev.touches[0]) return;
                    var t = ev.touches[0];
                    var rect = mc.getBoundingClientRect();
                    var ll = map.containerPointToLatLng(L.point(t.clientX - rect.left, t.clientY - rect.top));
                    var last = draftPts[draftPts.length - 1];
                    if (!last || Math.abs(last[0] - ll.lat) > 0.00025 || Math.abs(last[1] - ll.lng) > 0.00025) {
                        draftPts.push([ll.lat, ll.lng]);
                        renderDraft();
                    }
                }, { passive: true });
                mc.addEventListener('touchend', function() { lassoDown = false; }, { passive: true });

                refreshUI();
                window.invalidateZoneMapSize();
            </script>
        </body>
        </html>
    """.trimIndent()

    zoneMapWebView.loadDataWithBaseURL("https://maps.google.com", html, "text/html", "UTF-8", null)
    root.addView(zoneMapWebView)
    return root
}
