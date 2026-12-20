// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.webkit.WebView
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.letters.VisiblePage
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.delay

// Exclude payment, authentication and hidden controls. Never read field values into the app.
private const val fields = """
    const all = [...document.querySelectorAll('input,textarea,button,select')].slice(0,100);
    const controls = all.filter(e => {
        if (e.disabled || e.readOnly || !e.getClientRects().length || e.closest('[hidden],[inert]')) return false;
        const style = getComputedStyle(e);
        if (style.visibility != 'visible' || style.opacity === '0') return false;
        if (e.matches('button')) return true;
        if (e.matches('select') && (e.multiple || e.options.length > 30 ||
            [...e.options].some(o => o.label.length > 80))) return false;
        if (!e.matches('select,textarea,input[type=text],input[type=search],input:not([type])')) return false;
        const hint = [e.name,e.id,e.autocomplete,e.placeholder,e.labels?.[0]?.innerText].join(' ');
        return !/pass|pin|captcha|cc-|payment|account|bank|cvc|cvv|expiry|billing|支付|银行|账户|otp|code|card|credit|secret|token|one-time|密码|卡号|验证码|口令|身份证/i.test(hint);
    }).slice(0,12);
    const label = e => [e.tagName,e.type,e.id.slice(0,80),e.name.slice(0,80),
        (e.labels?.[0]?.innerText || e.placeholder || e.getAttribute('aria-label') ||
            (e.matches('button') ? e.innerText : e.name) || '').trim().slice(0,60)];
    const layout = controls.map(e => [...label(e), e.matches('select') ?
        [...e.options].map(o => o.matches(':disabled') || o.hidden ? '' : o.label.trim()) : []]);
    const choice = (e,v) => !e.matches('select') || (v && layout[controls.indexOf(e)][5].filter(x => x === v).length === 1);
"""

@Composable
internal fun SiteActions(web: WebView, origin: String, draft: String, active: () -> Boolean) {
    var info by remember { mutableIntStateOf(0) }
    var fill by remember { mutableStateOf(draft) }
    var layout by remember { mutableStateOf("") }
    var values by remember { mutableStateOf(mapOf<Int, String>()) }
    var baseline by remember { mutableStateOf<VisiblePage?>(null) }
    var diff by remember { mutableStateOf<VisiblePage.Difference?>(null) }
    val path = remember(web) { web.url.orEmpty() }
    val currentActive by rememberUpdatedState(active)
    val valid = "location.origin === " + JSONObject.quote(origin) + " && location.href === " + JSONObject.quote(path)
    fun execute(code: String, success: (String) -> Unit) {
        if (!currentActive() || web.url != path) {
            info = R.string.nt_blocked
            return
        }
        web.evaluateJavascript("(() => {if (!($valid)) return false; $code })()") { output ->
            if (currentActive() && web.url == path) {
                info = 0
                if (output == "false" || output == "null") info = R.string.nt_blocked
                else runCatching { success(output) }.onFailure { info = R.string.nt_blocked }
            }
        }
    }
    Text(stringResource(R.string.nt_fill_info), style = MaterialTheme.typography.bodySmall)
    if (layout.isEmpty()) {
        DraftField(fill, stringResource(R.string.nt_fill_label), 1000, maxLines = 4) { fill = it }
        if (fill.isNotBlank()) Button({
            execute(fields + """
                const e = document.activeElement;
                if (!controls.includes(e) || e.matches('button,select')) return false;
                const v = ${JSONObject.quote(fill)};
                if (e.maxLength >= 0 && v.length > e.maxLength) return false;
                e.value = v;
                e.dispatchEvent(new Event('input',{bubbles:true}));
                return true;
            """) { info = R.string.nt_filled }
        }, enabled = fill.length <= 1000) { Text(stringResource(R.string.nt_fill)) }
        TextButton({
            execute(fields + "return layout;") {
                require(it.length <= 64000)
                val parsed = JSONArray(it)
                require(parsed.length() in 1..12)
                for (index in 0 until parsed.length()) {
                    val row = parsed.getJSONArray(index)
                    require(row.length() == 6 && row.getJSONArray(5).length() <= 30 && (0..4).all { field -> row.get(field) is String })
                    require(row.getString(0) in setOf("INPUT", "TEXTAREA", "BUTTON", "SELECT"))
                }
                layout = parsed.toString()
            }
        }) { Text(stringResource(R.string.ni_form)) }
    } else {
        val rows = remember(layout) { JSONArray(layout) }
        for (i in 0 until rows.length()) {
            val row = rows.getJSONArray(i)
            val title = stringResource(R.string.ni_field, i + 1, row.getString(4))
            if (row.getString(0) == "BUTTON") {
                TextButton({
                    execute(fields + """
                        if (JSON.stringify(layout) !== JSON.stringify($layout)) return false;
                        controls[$i].scrollIntoView({block:'center'});
                        return true;
                    """) {}
                }) { Text(stringResource(R.string.ni_locate, title)) }
            } else if (row.getString(0) == "SELECT") {
                val options = row.getJSONArray(5)
                val choices = (0 until options.length()).map { options.getString(it) }.filter { it.isNotBlank() }
                var expanded by remember(layout, i) { mutableStateOf(false) }
                androidx.compose.foundation.layout.Box {
                    OutlinedButton({ expanded = true }) {
                        Text(stringResource(R.string.ni_select, title) + " " + values[i].orEmpty())
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.ni_clear_selection)) }, {
                            values = values - i
                            expanded = false
                        })
                        choices.distinct().filter { value -> choices.count { it == value } == 1 }.forEach { value ->
                            DropdownMenuItem({ Text(value) }, {
                                values = values + (i to value)
                                expanded = false
                            })
                        }
                    }
                }
            } else DraftField(values[i].orEmpty(), title, 500) { values = values + (i to it) }
        }
        val selected = values.filterValues { it.isNotBlank() }
        if (selected.isNotEmpty()) Button({
            val data = JSONObject(selected.mapKeys { it.key.toString() })
            execute(fields + """
                const data = $data;
                if (JSON.stringify(layout) !== JSON.stringify($layout)) return false;
                for (const [i,v] of Object.entries(data)) {
                    const e = controls[i];
                    if (!e || e.matches('button') || !choice(e,v) || (e.maxLength >= 0 && v.length > e.maxLength)) return false;
                }
                for (const [i,v] of Object.entries(data)) {
                    const e = controls[i];
                    if (e.matches('select')) e.selectedIndex = layout[i][5].indexOf(v);
                    else e.value = v;
                }
                for (const i of Object.keys(data)) {
                    const e = controls[i];
                    e.dispatchEvent(new Event('input',{bubbles:true}));
                    if (e.matches('select')) e.dispatchEvent(new Event('change',{bubbles:true}));
                }
                return true;
            """) { info = R.string.nt_filled; layout = ""; values = emptyMap() }
        }, enabled = selected.values.all { it.length <= 500 } && selected.values.sumOf { it.length } <= 2000) {
            Text(stringResource(R.string.ni_apply, selected.size, origin))
        }
        TextButton({ layout = ""; values = emptyMap() }) { Text(stringResource(R.string.settings_back)) }
    }
    HorizontalDivider()
    Text(stringResource(R.string.ni_watch_info), style = MaterialTheme.typography.bodySmall)
    var epoch by remember { mutableLongStateOf(0) }
    var remaining by remember { mutableIntStateOf(0) }
    fun sample(manual: Boolean) {
        val request = ++epoch
        execute("""
            const root = document.body;
            if (!root || root.querySelector('input[type=password],input[autocomplete=one-time-code]')) return false;
            const text = root.innerText.trim().slice(0,12000);
            return text ? [text] : false;
        """) {
            if (request != epoch) return@execute
            val next = VisiblePage(path, JSONArray(it).getString(0))
            val prior = baseline
            val change = prior?.difference(next)
            if (change != null || manual) diff = change
            baseline = next
            if (prior == null) remaining = 10
            if (manual && prior != null && change == null) info = R.string.ni_same
        }
    }
    LaunchedEffect(remaining) {
        if (remaining > 0) {
            delay(30_000)
            if (currentActive() && web.url == path) {
                sample(false)
                remaining--
            } else {
                epoch++
                baseline = null
                diff = null
                remaining = 0
            }
        }
    }
    TextButton({ sample(true) }) {
        Text(stringResource(if (baseline == null) R.string.ni_baseline else R.string.ni_compare))
    }
    if (remaining > 0) Text(stringResource(R.string.ni_remaining, remaining), style = MaterialTheme.typography.bodySmall)
    diff?.let {
        Text(stringResource(R.string.ni_before, it.before))
        Text(stringResource(R.string.ni_after, it.after))
    }
    if (baseline != null) TextButton({ epoch++; remaining = 0; baseline = null; diff = null; info = 0 }) { Text(stringResource(R.string.ni_erase)) }
    if (info != 0) Text(stringResource(info))
}
