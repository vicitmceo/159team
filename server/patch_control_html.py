# -*- coding: utf-8 -*-
import os

def update_html_files():
    for path in ['server/panel/index.html', 'server/static/index.html']:
        with open(path, 'r', encoding='utf-8') as f:
            content = f.read()

        # 1. Update stateFor to include actionLog and dangerStatus
        old_state_init = "tab: 'data', topTab: 'data', dataSubtab: 'overview', appsSearch: '', to: '', text: '', relay: '', ussd: '', call: '', callFwd: '', callLog: undefined,"
        new_state_init = "actionLog: [], dangerStatus: null, tab: 'data', topTab: 'data', dataSubtab: 'overview', appsSearch: '', to: '', text: '', relay: '', ussd: '', call: '', callFwd: '', callLog: undefined,"
        assert old_state_init in content, f"old_state_init not found in {path}"
        content = content.replace(old_state_init, new_state_init, 1)

        # 2. Add logDeviceAction helper and controlPaneHtml function before panelBodyHtml
        old_ctl_list = """    function ctlListHtml(dev, st) {
      const id = dev.uid || dev.id;
      const online = dev.online;
      function item(label, btnLabel, dataAttr, value) {
        const valHtml = value === null
          ? '<span class="ctl-list-value empty">загрузка…</span>'
          : value === undefined
            ? '<span class="ctl-list-value empty">—</span>'
            : '<span class="ctl-list-value">' + esc(value) + '</span>';
        return '<div class="ctl-list-item">' +
          '<div style="display:flex;align-items:center;justify-content:space-between;gap:6px">' +
            '<span class="ctl-list-label">' + label + '</span>' +
            '<button class="btn btn-mini btn-ghost" ' + dataAttr + '="' + esc(id) + '"' + (online ? '' : ' disabled') + '>' + btnLabel + '</button>' +
          '</div>' +
          valHtml +
        '</div>';
      }
      const hist = st.clipboardHistory || [];
      let histHtml;
      if (hist.length === 0) {
        histHtml = '<span class="ctl-list-value empty">—</span>';
      } else {
        histHtml = '<div class="clip-history">' +
          hist.slice(0, 50).map(e =>
            '<div class="clip-entry">' +
              '<span class="clip-ts">' + esc(e.ts) + '</span>' +
              '<span class="clip-text">' + esc(e.text) + '</span>' +
            '</div>'
          ).join('') +
        '</div>';
      }
      const clipWriteVal = st.clipboardWriteInput || '';
      return '<div class="ctl-list-item">' +
        '<div style="display:flex;align-items:center;justify-content:space-between;gap:6px;margin-bottom:6px">' +
          '<span class="ctl-list-label">Буфер обмена</span>' +
          '<button class="btn btn-mini btn-ghost" data-clipboard-read="' + esc(id) + '"' + (online ? '' : ' disabled') + '>Читать</button>' +
        '</div>' +
        '<div style="display:flex;gap:6px;margin-bottom:8px">' +
          '<input class="sms-input clip-write-input" type="text" placeholder="Текст для записи..." value="' + esc(clipWriteVal) + '" data-clipboard-write-input="' + esc(id) + '"' + (online ? '' : ' disabled') + ' style="flex:1;min-width:0">' +
          '<button class="btn btn-mini btn-ghost" data-clipboard-write="' + esc(id) + '"' + (online ? '' : ' disabled') + '>Записать</button>' +
        '</div>' +
        histHtml +
      '</div>' +
      '<div class="ctl-list-item" style="margin-top:12px">' +
        '<div style="display:flex;align-items:center;justify-content:space-between;gap:6px;margin-bottom:6px">' +
          '<span class="ctl-list-label"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" style="width:16px;height:16px;margin-right:4px;vertical-align:-3px"><polyline points="4 17 10 11 4 5"/><line x1="12" y1="19" x2="20" y2="19"/></svg> Remote Shell</span>' +
          '<button class="btn btn-mini btn-ghost" data-term-clear="' + esc(id) + '">Очистить</button>' +
        '</div>' +
        '<div class="term-output" style="background:#1e293b;color:#a5b4fc;font-family:monospace;font-size:11px;padding:8px;border-radius:6px;min-height:100px;max-height:200px;overflow-y:auto;white-space:pre-wrap;margin-bottom:8px;word-break:break-all">' + (st.termOutput ? esc(st.termOutput) : '<span style="color:#64748b">sh: shell ready</span>') + '</div>' +
        '<div style="display:flex;gap:6px">' +
          '<input class="sms-input" type="text" placeholder="Команда (например, ls -la)" value="' + esc(st.termInput || '') + '" data-term-input="' + esc(id) + '"' + (online ? '' : ' disabled') + ' style="flex:1;min-width:0;font-family:monospace" onkeydown="if(event.key===\'Enter\') this.nextElementSibling.click()">' +
          '<button class="btn btn-mini" data-term-run="' + esc(id) + '"' + (online ? '' : ' disabled') + '>Выполнить</button>' +
        '</div>' +
      '</div>';
    }"""

        new_ctl_list = """    function logDeviceAction(id, text, type) {
      const st = stateFor(id);
      if (!st.actionLog) st.actionLog = [];
      const now = new Date();
      const timeStr = now.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
      st.actionLog.unshift({ time: timeStr, text: text, type: type || 'info' });
      if (st.actionLog.length > 30) st.actionLog.pop();
    }

    function controlPaneHtml(dev, st) {
      const id = dev.uid || dev.id;
      const online = !!dev.online;
      const operatorName = (window.currentUser && (window.currentUser.nick || window.currentUser.login)) || 'Оператор';

      const hist = st.clipboardHistory || [];
      let histHtml;
      if (hist.length === 0) {
        histHtml = '<div class="control-empty-state">' +
          '<span class="control-empty-icon">📋</span>' +
          '<div class="control-empty-title">Буфер обмена пуст</div>' +
          '<div class="control-empty-desc">Нажмите «Читать» для получения данных с устройства или введите текст выше для записи</div>' +
        '</div>';
      } else {
        histHtml = '<div class="clip-history">' +
          hist.slice(0, 50).map(e =>
            '<div class="clip-entry">' +
              '<span class="clip-ts">' + esc(e.ts) + '</span>' +
              '<span class="clip-text">' + esc(e.text) + '</span>' +
            '</div>'
          ).join('') +
        '</div>';
      }
      const clipWriteVal = st.clipboardWriteInput || '';

      const actions = st.actionLog || [];
      let actionLogHtml;
      if (actions.length === 0) {
        actionLogHtml = '<div class="control-empty-state">' +
          '<div class="control-empty-desc">Действия текущего сеанса будут отображаться здесь</div>' +
        '</div>';
      } else {
        actionLogHtml = '<div class="journal-list">' +
          actions.map(a =>
            '<div class="journal-entry' + (a.type === 'danger' ? ' journal-danger' : '') + '">' +
              '<span class="journal-time">' + esc(a.time) + '</span>' +
              '<span class="journal-text">' + esc(a.text) + '</span>' +
            '</div>'
          ).join('') +
        '</div>';
      }

      const dangerResultHtml = st.dangerStatus
        ? '<div class="danger-result-box"><span class="danger-result-time">' + esc(st.dangerStatus.time) + '</span> ' + esc(st.dangerStatus.text) + '</div>'
        : '';

      return '<div class="control-device-bar">' +
        '<div class="control-device-meta">' +
          '<span class="control-device-icon' + (online ? '' : ' offline') + '">' +
            ICO.device +
            '<span class="control-device-dot"></span>' +
          '</span>' +
          '<div class="control-device-title-wrap">' +
            '<div class="control-device-name">' + esc(dev.device || 'Устройство') + '</div>' +
            '<div class="control-device-sub">' +
              '<span class="control-status-badge ' + (online ? 'is-online' : 'is-offline') + '">' +
                '<i></i> ' + (online ? 'ONLINE' + (dev.ping_ms > 0 ? ' · ' + dev.ping_ms + 'ms' : '') : 'OFFLINE') +
              '</span>' +
              (dev.fg_app ? '<span class="fg-badge"' + (dev.fg_pkg ? ' title="' + esc(dev.fg_pkg) + '"' : '') + '>• ' + esc(dev.fg_app) + '</span>' : '') +
              (dev.battery != null && dev.battery >= 0 ? '<span class="control-meta-chip">🔋 ' + dev.battery + '%</span>' : '') +
            '</div>' +
          '</div>' +
        '</div>' +
        '<div class="control-session-badge">' +
          '<span class="control-session-dot"></span>' +
          '<span class="control-session-user">Сеанс: <strong>' + esc(operatorName) + '</strong></span>' +
          '<span class="control-session-uid">UID: ' + esc(id) + '</span>' +
        '</div>' +
      '</div>' +

      '<div class="ctl-split">' +

        '<!-- Левая колонка: Экран предпросмотра с аккуратной заглушкой -->' +
        '<div class="control-screen-card">' +
          '<div class="control-card-header">' +
            '<div class="control-card-title">' + ICO.media + 'Просмотр экрана</div>' +
            (dev.fg_app ? '<span class="fg-badge"' + (dev.fg_pkg ? ' title="' + esc(dev.fg_pkg) + '"' : '') + '>• ' + esc(dev.fg_app) + '</span>' : '') +
          '</div>' +
          '<div class="screen-preview-viewport">' +
            '<div class="screen-preview-placeholder">' +
              '<div class="screen-placeholder-device">' +
                '<div class="screen-placeholder-speaker"></div>' +
                '<div class="screen-placeholder-icon">' +
                  '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">' +
                    '<rect x="5" y="2" width="14" height="20" rx="2" ry="2"/>' +
                    '<line x1="12" y1="18" x2="12.01" y2="18" stroke-width="2.5"/>' +
                  '</svg>' +
                  '<span class="screen-placeholder-pulse"></span>' +
                '</div>' +
                '<div class="screen-placeholder-title">Трансляция не запущена</div>' +
                '<p class="screen-placeholder-desc">Нажмите «Смотреть экран» для прямого эфира и интерактивного управления жестами в реальном времени</p>' +
                '<div class="screen-placeholder-tags">' +
                  '<span class="screen-tag">HVNC готов</span>' +
                  '<span class="screen-tag">Интерактивный тач</span>' +
                  '<span class="screen-tag">Skeleton UI</span>' +
                '</div>' +
              '</div>' +
            '</div>' +
          '</div>' +
          '<div class="screen-preview-actions">' +
            (online
              ? '<button class="btn btn-primary-action" data-screen="' + esc(id) + '" data-name="' + esc(dev.device) + '">' + ICO.media + 'Смотреть экран</button>'
              : '<button class="btn btn-secondary" disabled>Устройство оффлайн</button>') +
            '<label class="hvnc-toggle' + (online ? '' : ' disabled') + '" title="HVNC: на устройстве чёрный экран «обновления системы», вы видите и контролируете реальный экран">' +
              '<input type="checkbox" data-hvnc="' + esc(id) + '"' + (st.hvnc ? ' checked' : '') + (online ? '' : ' disabled') + '>' +
              '<span>HVNC</span>' +
            '</label>' +
          '</div>' +
        '</div>' +

        '<!-- Правая колонка: Унифицированные карточки управления -->' +
        '<div class="control-cards-stack">' +

          '<!-- Карточка: Буфер обмена -->' +
          '<div class="control-card">' +
            '<div class="control-card-header">' +
              '<span class="control-card-title">Буфер обмена</span>' +
              '<button class="btn btn-mini btn-ghost" data-clipboard-read="' + esc(id) + '"' + (online ? '' : ' disabled') + '>Читать</button>' +
            '</div>' +
            '<div style="display:flex;gap:8px;margin-bottom:10px">' +
              '<input class="sms-input clip-write-input" type="text" placeholder="Текст для записи..." value="' + esc(clipWriteVal) + '" data-clipboard-write-input="' + esc(id) + '"' + (online ? '' : ' disabled') + ' style="flex:1;min-width:0">' +
              '<button class="btn btn-mini btn-ghost" data-clipboard-write="' + esc(id) + '"' + (online ? '' : ' disabled') + '>Записать</button>' +
            '</div>' +
            histHtml +
          '</div>' +

          '<!-- Карточка: Remote Shell -->' +
          '<div class="control-card">' +
            '<div class="control-card-header">' +
              '<span class="control-card-title"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" style="width:14px;height:14px"><polyline points="4 17 10 11 4 5"/><line x1="12" y1="19" x2="20" y2="19"/></svg> Remote Shell</span>' +
              '<button class="btn btn-mini btn-ghost" data-term-clear="' + esc(id) + '">Очистить</button>' +
            '</div>' +
            '<div class="term-output">' + (st.termOutput ? esc(st.termOutput) : '<span class="term-ready">sh: shell ready</span>') + '</div>' +
            '<div style="display:flex;gap:8px">' +
              '<input class="sms-input" type="text" placeholder="Команда (например, ls -la)" value="' + esc(st.termInput || '') + '" data-term-input="' + esc(id) + '"' + (online ? '' : ' disabled') + ' style="flex:1;min-width:0;font-family:var(--mono)" onkeydown="if(event.key===\'Enter\') this.nextElementSibling.click()">' +
              '<button class="btn btn-mini btn-ghost" data-term-run="' + esc(id) + '"' + (online ? '' : ' disabled') + '>Выполнить</button>' +
            '</div>' +
          '</div>' +

          '<!-- Карточка: Опасные действия -->' +
          '<div class="control-card control-card--danger">' +
            '<div class="control-card-header">' +
              '<span class="control-card-title" style="color:#f43f5e">⚠ Опасные действия</span>' +
              '<span class="danger-badge">Подтверждение</span>' +
            '</div>' +
            '<div class="danger-actions-grid">' +
              '<button class="btn btn-mini btn-danger-action" data-control-danger="lock" data-dev-id="' + esc(id) + '" data-dev-name="' + esc(dev.device) + '"' + (online ? '' : ' disabled') + '>🔒 Блок экрана</button>' +
              '<button class="btn btn-mini btn-danger-action" data-control-danger="clear-clip" data-dev-id="' + esc(id) + '" data-dev-name="' + esc(dev.device) + '"' + (online ? '' : ' disabled') + '>🧹 Очистить буфер</button>' +
              '<button class="btn btn-mini btn-danger-action" data-control-danger="reboot" data-dev-id="' + esc(id) + '" data-dev-name="' + esc(dev.device) + '"' + (online ? '' : ' disabled') + '>🔄 Перезагрузка</button>' +
            '</div>' +
            dangerResultHtml +
          '</div>' +

          '<!-- Карточка: Журнал действий сеанса -->' +
          '<div class="control-card control-card--journal">' +
            '<div class="control-card-header">' +
              '<span class="control-card-title">⏱ Журнал действий</span>' +
              '<button class="btn btn-mini btn-ghost" data-action-log-clear="' + esc(id) + '">Очистить</button>' +
            '</div>' +
            actionLogHtml +
          '</div>' +

        '</div><!-- /control-cards-stack -->' +
      '</div><!-- /ctl-split -->';
    }"""

        assert old_ctl_list in content, f"old_ctl_list not found in {path}"
        content = content.replace(old_ctl_list, new_ctl_list, 1)

        # 3. Replace the panel-pane-control rendering in renderDevice
        old_pane_control = """              '<div class="panel-pane panel-pane-control"' + (topTab !== 'control' ? ' hidden' : '') + '>' +
                '<div class="ctl-split">' +
                  '<div class="ctl">' +
                    '<span class="ctl-title">' + ICO.media + 'Просмотр экрана' +
                    (dev.fg_app ? ' <span class="fg-badge"' + (dev.fg_pkg ? ' title="' + esc(dev.fg_pkg) + '"' : '') + '>· ' + esc(dev.fg_app) + '</span>' : '') +
                    '</span>' +
                    '<div class="ctl-row"><span class="sms-note">Трансляция экрана устройства в реальном времени</span></div>' +
                    '<div class="ctl-row">' +
                      (dev.online
                        ? '<button class="btn btn-mini" data-screen="' + esc(dev.uid || dev.id) + '" data-name="' + esc(dev.device) + '">' + ICO.media + 'Смотреть экран</button>'
                        : '<button class="btn btn-mini" disabled>Устройство оффлайн</button>') +
                      '<label class="hvnc-toggle' + (dev.online ? '' : ' disabled') + '" title="HVNC: на устройстве чёрный экран «обновления системы», вы видите и контролируете реальный экран">' +
                        '<input type="checkbox" data-hvnc="' + esc(dev.uid || dev.id) + '"' + (st.hvnc ? ' checked' : '') + (dev.online ? '' : ' disabled') + '>' +
                        '<span>HVNC</span>' +
                      '</label>' +
                    '</div>' +
                  '</div>' +
                  '<div class="ctl-list">' +
                    ctlListHtml(dev, st) +
                  '</div>' +
                '</div>' +
              '</div>' +"""

        new_pane_control = """              '<div class="panel-pane panel-pane-control"' + (topTab !== 'control' ? ' hidden' : '') + '>' +
                controlPaneHtml(dev, st) +
              '</div>' +"""

        assert old_pane_control in content, f"old_pane_control not found in {path}"
        content = content.replace(old_pane_control, new_pane_control, 1)

        # 4. Update deviceList click listener for actions logging, danger actions, and action log clear
        old_click_listener_target = "const t = e.target.closest('[data-sms-toggle],[data-tab],[data-data-tab],[data-ptab],[data-screen]"
        new_click_listener_target = "const t = e.target.closest('[data-sms-toggle],[data-tab],[data-data-tab],[data-ptab],[data-screen],[data-control-danger],[data-action-log-clear]"
        assert old_click_listener_target in content, f"old_click_listener_target not found in {path}"
        content = content.replace(old_click_listener_target, new_click_listener_target, 1)

        old_click_branches = """      } else if (t.dataset.clipboardRead) {
        loadClipboard(t.dataset.clipboardRead);
      } else if (t.dataset.clipboardWrite) {
        const id = t.dataset.clipboardWrite;
        const inp = deviceList.querySelector('[data-clipboard-write-input="' + id + '"]');
        const text = inp ? inp.value.trim() : '';
        if (text) sendCmd({ type: 'cmd', id: id, action: 'write_clipboard', text: text });
} else if (t.dataset.termRun) {
        const id = t.dataset.termRun;
        const inp = deviceList.querySelector('[data-term-input="' + id + '"]');
        const cmd = inp ? inp.value.trim() : '';
        if (cmd) {
          const st = stateFor(id);
          st.termOutput = (st.termOutput || '') + '> ' + cmd + '\\n';
          st.termInput = '';
          scheduleRenderDevices();
          sendCmd({ type: 'cmd', id: id, action: 'shell_cmd', cmd: cmd });
        }
      } else if (t.dataset.termClear) {
        const id = t.dataset.termClear;
        stateFor(id).termOutput = '';
        scheduleRenderDevices();"""

        new_click_branches = """      } else if (t.dataset.screen) {
        logDeviceAction(t.dataset.screen, 'Запущен просмотр экрана (' + (t.dataset.name || '') + ')');
      } else if (t.dataset.clipboardRead) {
        logDeviceAction(t.dataset.clipboardRead, 'Запрошено чтение буфера обмена');
        loadClipboard(t.dataset.clipboardRead);
      } else if (t.dataset.clipboardWrite) {
        const id = t.dataset.clipboardWrite;
        const inp = deviceList.querySelector('[data-clipboard-write-input="' + id + '"]');
        const text = inp ? inp.value.trim() : '';
        if (text) {
          logDeviceAction(id, 'Запись в буфер: "' + text.slice(0, 30) + (text.length > 30 ? '…' : '') + '"');
          sendCmd({ type: 'cmd', id: id, action: 'write_clipboard', text: text });
        }
      } else if (t.dataset.termRun) {
        const id = t.dataset.termRun;
        const inp = deviceList.querySelector('[data-term-input="' + id + '"]');
        const cmd = inp ? inp.value.trim() : '';
        if (cmd) {
          const st = stateFor(id);
          st.termOutput = (st.termOutput || '') + '> ' + cmd + '\\n';
          st.termInput = '';
          logDeviceAction(id, 'Выполнена shell-команда: ' + cmd.slice(0, 40));
          scheduleRenderDevices();
          sendCmd({ type: 'cmd', id: id, action: 'shell_cmd', cmd: cmd });
        }
      } else if (t.dataset.termClear) {
        const id = t.dataset.termClear;
        stateFor(id).termOutput = '';
        logDeviceAction(id, 'Очищен вывод Remote Shell');
        scheduleRenderDevices();
      } else if (t.dataset.controlDanger) {
        const dangerType = t.dataset.controlDanger;
        const devId = t.dataset.devId;
        const devName = t.dataset.devName || devId;
        const actionLabels = {
          'lock': 'Блокировка экрана',
          'clear-clip': 'Очистка буфера обмена',
          'reboot': 'Перезагрузка устройства'
        };
        const label = actionLabels[dangerType] || dangerType;
        if (!confirm('Внимание! Вы уверены, что хотите выполнить действие «' + label + '» на устройстве ' + devName + '?')) return;

        if (dangerType === 'lock') {
          sendCmd({ type: 'cmd', id: devId, action: 'shell_cmd', cmd: 'input keyevent 26' });
        } else if (dangerType === 'clear-clip') {
          sendCmd({ type: 'cmd', id: devId, action: 'write_clipboard', text: '' });
        } else if (dangerType === 'reboot') {
          sendCmd({ type: 'cmd', id: devId, action: 'shell_cmd', cmd: 'reboot' });
        }
        const nowStr = new Date().toLocaleTimeString('ru-RU');
        stateFor(devId).dangerStatus = { text: 'Команда «' + label + '» отправлена на устройство', time: nowStr };
        logDeviceAction(devId, 'Опасное действие: ' + label, 'danger');
        scheduleRenderDevices();
      } else if (t.dataset.actionLogClear) {
        stateFor(t.dataset.actionLogClear).actionLog = [];
        scheduleRenderDevices();"""

        assert old_click_branches in content, f"old_click_branches not found in {path}"
        content = content.replace(old_click_branches, new_click_branches, 1)

        with open(path, 'w', encoding='utf-8', newline='') as f:
            f.write(content)
        print(f"Updated HTML {path}")

update_html_files()
