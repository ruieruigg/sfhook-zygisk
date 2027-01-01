(function () {
  'use strict';

  var API_BASE = (location.protocol === 'http:' && location.port === '8787')
    ? ''
    : 'http://127.0.0.1:8787';
  var TOKEN = window.SFHOOK_WEBUI_TOKEN || '';
  var licensed = false;
  var savedMode = 'relay';
  var savedSources = '4';

  var el = {
    status: document.getElementById('status'),
    version: document.getElementById('version'),
    device: document.getElementById('device'),
    card: document.getElementById('card'),
    deviceBox: document.getElementById('deviceBox'),
    cardBox: document.getElementById('cardBox'),
    remain: document.getElementById('remain'),
    activation: document.getElementById('activation'),
    cardInput: document.getElementById('cardInput'),
    activate: document.getElementById('activateBtn'),
    unbind: document.getElementById('unbindBtn'),
    enabled: document.getElementById('enabled'),
    debugLog: document.getElementById('debugLog'),
    modeSelect: document.getElementById('modeSelect'),
    modeOpen: document.getElementById('modeOpenBtn'),
    modeLabel: document.getElementById('modeLabel'),
    modeModal: document.getElementById('modeModal'),
    modeClose: document.getElementById('modeCloseBtn'),
    modeSave: document.getElementById('modeSaveBtn'),
    modeMsg: document.getElementById('modeMsg'),
    presetField: document.getElementById('presetField'),
    presetOpen: document.getElementById('presetOpenBtn'),
    presetLabel: document.getElementById('presetLabel'),
    presetModal: document.getElementById('presetModal'),
    presetClose: document.getElementById('presetCloseBtn'),
    logSize: document.getElementById('logSize'),
    logActions: document.getElementById('logActions'),
    exportLog: document.getElementById('exportLogBtn'),
    clearLog: document.getElementById('clearLogBtn'),
    notice: document.getElementById('notice'),
    message: document.getElementById('message'),
    refresh: document.getElementById('refreshBtn'),
    updateMsg: document.getElementById('updateMsg'),
    updateBox: document.getElementById('updateBox'),
    updateLog: document.getElementById('updateLog'),
    updateBtn: document.getElementById('updateBtn'),
    sgsUpdateBtn: document.getElementById('sgsUpdateBtn'),
    sgsModal: document.getElementById('sgsModal'),
    sgsModalText: document.getElementById('sgsModalText'),
    sgsProgress: document.getElementById('sgsProgress'),
    sgsBar: document.getElementById('sgsBar'),
    sgsStatusMsg: document.getElementById('sgsStatusMsg'),
    sgsLaterBtn: document.getElementById('sgsLaterBtn'),
    sgsNowBtn: document.getElementById('sgsNowBtn'),
    updateProgress: document.getElementById('updateProgress'),
    updateBar: document.getElementById('updateBar'),
    pull: document.getElementById('pullIndicator'),
    content: document.getElementById('content'),
    toast: document.getElementById('toast')
  };
  var toastTimer = null;

  function showToast(text, kind) {
    if (!el.toast) return;
    el.toast.textContent = text || '';
    el.toast.className = 'toast show' + (kind ? ' ' + kind : '');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
      el.toast.className = 'toast';
    }, 2200);
  }

  function setMessage(text, kind) {
    if (!el.message) return;
    el.message.textContent = text || '';
    el.message.className = 'message' + (kind ? ' ' + kind : '');
  }

  function request(path, method, body) {
    var options = {
      method: method || 'GET',
      headers: {
        'X-SFHOOK-Token': TOKEN,
        'Content-Type': 'application/json'
      },
      cache: 'no-store'
    };
    if (body !== undefined) {
      options.body = JSON.stringify(body);
    }
    return fetch(API_BASE + path, options).then(function (response) {
      if (response.status === 403) {
        throw new Error('WebUI token 无效，重启模块后刷新页面');
      }
      return response.text().then(function (text) {
        var data;
        try {
          data = text ? JSON.parse(text) : {};
        } catch (e) {
          throw new Error('响应格式错误');
        }
        if (!response.ok) {
          throw new Error(data.message || ('HTTP ' + response.status));
        }
        if (data.ok === false) {
          throw new Error(data.message || '操作失败');
        }
        return data;
      });
    });
  }

  function formatBytes(n) {
    n = Number(n || 0);
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1048576).toFixed(2) + ' MB';
  }

  function renderStatus(data) {
    licensed = !!data.licensed;
    el.version.textContent = data.module_version || '-';
    el.device.textContent = data.device_id || '-';
    el.card.textContent = data.card || '-';
    el.remain.textContent = data.remain_text || '-';
    if (el.status) {
      if (data.licensed) {
        el.status.textContent = '已授权';
        el.status.className = 'status ok';
      } else {
        el.status.textContent = '未授权';
        el.status.className = 'status off';
      }
    }
    el.enabled.checked = licensed && data.enabled !== false;
    el.enabled.disabled = false;
    if (el.debugLog) el.debugLog.checked = !!data.debug_log;
    if (el.activation) el.activation.textContent = data.activated ? '已激活' : (data.licensed ? '已激活' : '未激活');
    if (el.modeSelect) el.modeSelect.value = data.mode === 'hook' ? 'hook' : 'relay';
    if (el.modeLabel) el.modeLabel.textContent = data.mode === 'hook' ? 'Hook 模式' : '中继模式';
    var modeRadios = document.querySelectorAll('input[name="modeOption"]');
    for (var mi = 0; mi < modeRadios.length; mi++) {
      modeRadios[mi].checked = (modeRadios[mi].value === (data.mode === 'hook' ? 'hook' : 'relay'));
    }
    var srcText = String(data.inject_sources || '4');
    if (el.presetLabel) el.presetLabel.textContent = '跟随 App 自动匹配';
    if (el.presetField) el.presetField.style.display = (data.mode === 'hook') ? 'none' : '';
    savedMode = data.mode === 'hook' ? 'hook' : 'relay';
    savedSources = srcText;
    updateSaveVisibility();
    if (el.logSize) el.logSize.textContent = formatBytes(data.log_size);
    if (el.logActions) el.logActions.style.display = data.debug_log ? '' : 'none';
    if (!licensed) {
      var msg = data.message || '未激活，请先激活';
      setMessage(msg, 'error');
    } else if (data.message) {
      setMessage(data.message, 'ok');
    }
  }

  function refresh() {
    return request('/api/status').then(renderStatus).catch(function (error) {
      setMessage(error.message, 'error');
      if (el.status) {
        el.status.textContent = '离线';
        el.status.className = 'status off';
      }
    });
  }

  function renderNotice(text) {
    var value = String(text || '-').replace(/\r/g, '').replace(/[ \t]+\n/g, '\n').replace(/\n{2,}/g, '\n').replace(/^\s+|\s+$/g, '');
    if (!value) value = '-';
    el.notice.textContent = '';
    var re = /https?:\/\/[^\s<>"'，。；：！？）)】\]]+/g;
    var last = 0;
    var match;
    while ((match = re.exec(value)) !== null) {
      if (match.index > last) {
        el.notice.appendChild(document.createTextNode(value.slice(last, match.index)));
      }
      var raw = match[0];
      var url = raw.replace(/[.,;:!?]+$/, '');
      var trail = raw.slice(url.length);
      var a = document.createElement('a');
      a.href = url;
      a.textContent = url;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      el.notice.appendChild(a);
      if (trail) {
        el.notice.appendChild(document.createTextNode(trail));
      }
      last = match.index + raw.length;
    }
    if (last < value.length) {
      el.notice.appendChild(document.createTextNode(value.slice(last)));
    }
  }

  function refreshNotice() {
    return request('/api/notice').then(function (data) {
      renderNotice(data.notice || '-');
    }).catch(function (error) {
      renderNotice(error.message);
    });
  }

  function withBusy(button, promise) {
    button.disabled = true;
    return promise.finally(function () {
      button.disabled = false;
    });
  }

  el.activate.addEventListener('click', function () {
    var card = el.cardInput.value.trim();
    if (!card) {
      setMessage('请输入卡密', 'error');
      return;
    }
    withBusy(el.activate, request('/api/activate', 'POST', { card: card }).then(function (data) {
      renderStatus(data);
      showToast('激活成功');
      el.cardInput.value = '';
    }).catch(function (error) {
      showToast(error.message, 'error');
    }));
  });

  el.unbind.addEventListener('click', function () {
    if (!confirm('确认解绑当前设备？')) {
      return;
    }
    withBusy(el.unbind, request('/api/unbind', 'POST', {}).then(function () {
      setMessage('解绑成功', 'ok');
      return refresh();
    }).catch(function (error) {
      setMessage(error.message, 'error');
    }));
  });

  el.enabled.addEventListener('change', function () {
    if (el.enabled.checked && !licensed) {
      el.enabled.checked = false;
      setMessage('未激活，请先激活', 'error');
      showToast('未激活，请先激活', 'error');
      return;
    }
    withBusy(el.enabled, request('/api/config', 'POST', { enabled: el.enabled.checked }).then(function (data) {
      renderStatus(data);
      setMessage(el.enabled.checked ? 'Hook 已启用' : 'Hook 已停用', 'ok');
    }).catch(function (error) {
      setMessage(error.message, 'error');
      showToast(error.message, 'error');
      return refresh();
    }));
  });

  el.enabled.addEventListener('keydown', function (event) {
    if (!licensed && (event.key === 'Enter' || event.key === ' ')) {
      event.preventDefault();
      showToast('未激活，请先激活', 'error');
    }
  });

  if (el.debugLog) {
    el.debugLog.addEventListener('change', function () {
      withBusy(el.debugLog, request('/api/config', 'POST', { debug_log: el.debugLog.checked }).then(function (data) {
        renderStatus(data);
        setMessage(el.debugLog.checked ? '调试日志已开启' : '调试日志已关闭', 'ok');
        showToast(el.debugLog.checked ? '调试日志已开启' : '调试日志已关闭');
      }).catch(function (error) {
        setMessage(error.message, 'error');
        showToast(error.message, 'error');
        return refresh();
      }));
    });
  }

  function updateSaveVisibility() {
    if (!el.modeSave) return;
    var mode = el.modeSelect ? el.modeSelect.value : savedMode;
    el.modeSave.style.display = (mode !== savedMode) ? '' : 'none';
  }

  function copyText(text) {
    if (!text || text === '-') return;
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { showToast('已复制'); }).catch(function () { fallbackCopy(text); });
    } else {
      fallbackCopy(text);
    }
  }

  function fallbackCopy(text) {
    try {
      var ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      document.execCommand('copy');
      document.body.removeChild(ta);
      showToast('已复制');
    } catch (e) {
      showToast('复制失败', 'error');
    }
  }

  function openModeModal() {
    if (el.modeModal) el.modeModal.style.display = 'flex';
  }

  function closeModeModal() {
    if (el.modeModal) el.modeModal.style.display = 'none';
  }

  function updatePresetLabel() {}

  function openPresetModal() {
    if (!el.presetModal) return;
    el.presetModal.style.display = 'flex';
  }

  function closePresetModal() {
    if (!el.presetModal) return;
    el.presetModal.style.display = 'none';
  }

  function saveModeConfig() {
    if (!el.modeSelect) return;
    var mode = el.modeSelect.value;
    var body = { mode: mode };
    withBusy(el.modeSave, request('/api/config', 'POST', body).then(function (data) {
      renderStatus(data);
      updatePresetLabel();
      closePresetModal();
      updateSaveVisibility();
      showToast('配置已保存');
    }).catch(function (error) {
      showToast(error.message, 'error');
    }));
  }

  if (el.modeSave) {
    el.modeSave.addEventListener('click', saveModeConfig);
  }
  if (el.modeSelect) {
    el.modeSelect.addEventListener('change', function () {
      if (el.presetField) el.presetField.style.display = (el.modeSelect.value === 'hook') ? 'none' : '';
      updateSaveVisibility();
      if (el.modeSelect.value !== 'relay') closePresetModal();
    });
  }
  if (el.presetOpen) {
    el.presetOpen.addEventListener('click', openPresetModal);
  }
  if (el.presetClose) {
    el.presetClose.addEventListener('click', closePresetModal);
  }
  if (el.presetModal) {
    el.presetModal.addEventListener('click', function (event) {
      if (event.target === el.presetModal) closePresetModal();
    });
  }
  var presetRadios = document.querySelectorAll('input[name="sourcePreset"]');
  for (var pi = 0; pi < presetRadios.length; pi++) {
    presetRadios[pi].addEventListener('change', updatePresetLabel);
  }
  if (el.modeOpen) {
    el.modeOpen.addEventListener('click', openModeModal);
  }
  if (el.modeClose) {
    el.modeClose.addEventListener('click', closeModeModal);
  }
  if (el.modeModal) {
    el.modeModal.addEventListener('click', function (event) {
      if (event.target === el.modeModal) closeModeModal();
    });
  }
  var modeOptionRadios = document.querySelectorAll('input[name="modeOption"]');
  for (var mo = 0; mo < modeOptionRadios.length; mo++) {
    modeOptionRadios[mo].addEventListener('change', function () {
      if (!this.checked) return;
      if (el.modeSelect) el.modeSelect.value = this.value;
      if (el.modeLabel) el.modeLabel.textContent = this.value === 'hook' ? 'Hook 模式' : '中继模式';
      if (el.modeSelect) {
        try { el.modeSelect.dispatchEvent(new Event('change')); } catch (e) {}
      }
      closeModeModal();
    });
  }

  if (el.deviceBox) {
    el.deviceBox.addEventListener('click', function () { copyText(el.device ? el.device.textContent : ''); });
  }
  if (el.cardBox) {
    el.cardBox.addEventListener('click', function () { copyText(el.card ? el.card.textContent : ''); });
  }

  if (el.exportLog) {
    el.exportLog.addEventListener('click', function () {
      withBusy(el.exportLog, fetch(API_BASE + '/api/log/export', {
        method: 'GET',
        headers: { 'X-SFHOOK-Token': TOKEN },
        cache: 'no-store'
      }).then(function (response) {
        return response.json().then(function (data) {
          if (!data.ok) throw new Error(data.message || ('HTTP ' + response.status));
          var path = data.path || ('Download/' + (data.name || 'sfhook-log.txt'));
          showToast('日志已导出到 ' + path);
          return path;
        });
      }).catch(function (error) {
        showToast(error.message, 'error');
      }));
    });
  }

  if (el.clearLog) {
    el.clearLog.addEventListener('click', function () {
      if (!confirm('确认清空调试日志？')) return;
      withBusy(el.clearLog, request('/api/log/clear', 'POST', {}).then(function (data) {
        renderStatus(data);
        showToast('日志已清空');
      }).catch(function (error) {
        showToast(error.message, 'error');
      }));
    });
  }

  function syncUpdateBox() {
    if (!el.updateBox) return;
    var hasMsg = !!(el.updateMsg && el.updateMsg.textContent);
    var hasLog = !!(el.updateLog && el.updateLog.style.display !== 'none' && el.updateLog.textContent);
    var hasProgress = !!(el.updateProgress && el.updateProgress.style.display !== 'none');
    el.updateBox.classList.toggle('show', hasMsg || hasLog || hasProgress);
  }

  function setUpdateMessage(text, kind) {
    if (!el.updateMsg) return;
    el.updateMsg.textContent = text || '';
    el.updateMsg.title = text || '';
    el.updateMsg.className = 'message update-msg' + (kind ? ' ' + kind : '');
    syncUpdateBox();
  }

  function showUpdateLog(text) {
    if (!el.updateLog) return;
    if (!text) {
      el.updateLog.style.display = 'none';
      el.updateLog.textContent = '';
      syncUpdateBox();
      return;
    }
    el.updateLog.style.display = '';
    el.updateLog.textContent = text;
    syncUpdateBox();
  }

  var progressTimer = null;
  var updateMode = 'check';

  function setUpdateButton(text, primary) {
    if (!el.updateBtn) return;
    el.updateBtn.textContent = text;
    el.updateBtn.className = (primary ? 'small' : 'secondary small');
  }

  function setProgressBar(percent) {
    if (!el.updateProgress || !el.updateBar) return;
    var p = Math.max(0, Math.min(100, Number(percent || 0)));
    el.updateProgress.style.display = '';
    el.updateBar.style.width = p + '%';
    syncUpdateBox();
  }

  function stopProgress() {
    if (progressTimer) {
      clearInterval(progressTimer);
      progressTimer = null;
    }
  }

  function startProgressPoll() {
    stopProgress();
    setProgressBar(0);
    progressTimer = setInterval(function () {
      request('/api/update/progress').then(function (data) {
        if (!data || !data.stage) return;
        setProgressBar(data.percent || 0);
        if (data.stage === 'download') {
          setUpdateMessage('正在下载 ' + Math.round(data.percent || 0) + '%', '');
        } else if (data.stage === 'verify') {
          setUpdateMessage('正在校验更新包...', '');
        } else if (data.stage === 'install') {
          setUpdateMessage('正在安装...', '');
        }
      }).catch(function () {});
    }, 400);
  }

  function doUpdateCheck(btn) {
    setUpdateMessage('检查中...', '');
    showUpdateLog('');
    btn.disabled = true;
    request('/api/update/check').then(function (data) {
      btn.disabled = false;
      if (data.has_update) {
        updateMode = 'apply';
        setUpdateButton('立即更新', true);
        setUpdateMessage('发现新版本 ' + data.latest_version, 'ok');
        var log = data.changelog || '';
        if (log) showUpdateLog('更新说明：\n' + log);
      } else {
        updateMode = 'check';
        setUpdateButton('检查模块更新', false);
        setUpdateMessage('已是最新版本', 'ok');
      }
    }).catch(function (error) {
      btn.disabled = false;
      setUpdateMessage(error.message, 'error');
      if (updateMode === 'apply') {
        setUpdateButton('立即更新', true);
      } else {
        setUpdateButton('检查模块更新', false);
      }
    });
  }

  function doUpdateApply(btn) {
    if (!confirm('确认下载并安装新版本？安装完成后需要重启设备。')) return;
    btn.disabled = true;
    setUpdateMessage('准备更新...', '');
    showUpdateLog('');
    startProgressPoll();
    request('/api/update/apply', 'POST', {}).then(function (data) {
      btn.disabled = false;
      stopProgress();
      setProgressBar(100);
      setUpdateMessage('已安装 ' + (data.latest_version || '新版本') + '，重启后生效', 'ok');
      if (data.output) showUpdateLog(data.output);
      updateMode = 'reboot';
      setUpdateButton('重启设备', true);
      showToast('更新完成，请重启设备');
    }).catch(function (error) {
      btn.disabled = false;
      stopProgress();
      if (el.updateProgress) el.updateProgress.style.display = 'none';
      syncUpdateBox();
      setUpdateMessage(error.message, 'error');
      showToast(error.message, 'error');
      updateMode = 'apply';
      setUpdateButton('立即更新', true);
    });
  }

  function doReboot(btn) {
    if (!confirm('确认重启设备？')) return;
    btn.disabled = true;
    request('/api/update/reboot', 'POST', {}).then(function () {
      showToast('正在重启...');
    }).catch(function (error) {
      btn.disabled = false;
      showToast(error.message, 'error');
    });
  }


  var sgsUpdating = false;
  var sgsRebootPending = false;
  var sgsPollTimer = null;

  function resetSgsModal(data) {
    if (!el.sgsModal) return;
    var text = '发现新版本 ' + (data.latest_version || '') +
      '（当前 ' + (data.current_version || '') + '）';
    if (data.release_desc) text += '\n\n' + data.release_desc;
    if (el.sgsModalText) el.sgsModalText.textContent = text;
    if (el.sgsProgress) el.sgsProgress.style.display = 'none';
    if (el.sgsBar) el.sgsBar.style.width = '0%';
    if (el.sgsStatusMsg) {
      el.sgsStatusMsg.textContent = '';
      el.sgsStatusMsg.className = 'message';
    }
    if (el.sgsNowBtn) {
      el.sgsNowBtn.style.display = '';
      el.sgsNowBtn.disabled = false;
      el.sgsNowBtn.textContent = '立即更新';
    }
    if (el.sgsLaterBtn) {
      el.sgsLaterBtn.disabled = false;
      el.sgsLaterBtn.textContent = '稍后';
    }
    sgsUpdating = false;
    if (sgsPollTimer) {
      clearTimeout(sgsPollTimer);
      sgsPollTimer = null;
    }
  }

  function openSgsModal(data) {
    if (!el.sgsModal) return;
    resetSgsModal(data);
    el.sgsModal.style.display = 'flex';
  }

  function closeSgsModal() {
    if (!el.sgsModal || sgsUpdating) return;
    el.sgsModal.style.display = 'none';
    if (sgsPollTimer) {
      clearTimeout(sgsPollTimer);
      sgsPollTimer = null;
    }
  }

  function setSgsStatus(text, kind) {
    if (!el.sgsStatusMsg) return;
    el.sgsStatusMsg.textContent = text || '';
    el.sgsStatusMsg.className = 'message' + (kind ? ' ' + kind : '');
  }

  function pollSgsProgress() {
    request('/api/sgs/progress').then(function (data) {
      var pct = Math.max(0, Math.min(100, Number(data.percent || 0)));
      if (el.sgsProgress) {
        el.sgsProgress.style.display = '';
        el.sgsBar.style.width = pct + '%';
      }
      if (data.stage === 'download') {
        setSgsStatus('正在下载 ' + Math.round(pct) + '%', '');
      } else if (data.stage === 'verify') {
        setSgsStatus('正在校验安装包...', '');
      } else if (data.stage === 'install') {
        setSgsStatus('正在安装小哥APP...', '');
      } else if (data.stage === 'priv') {
        setSgsStatus('正在重做系统化与权限白名单...', '');
      } else if (data.stage === 'done') {
        sgsUpdating = false;
        if (el.sgsProgress) el.sgsProgress.style.display = '';
        if (el.sgsBar) el.sgsBar.style.width = '100%';
        var res = data.result || {};
        sgsRebootPending = true;
        setSgsStatus('小哥APP已更新到 ' + (res.installed_version || res.latest_version || '') + '，重启后生效', 'ok');
        if (el.sgsNowBtn) {
          el.sgsNowBtn.style.display = '';
          el.sgsNowBtn.disabled = false;
          el.sgsNowBtn.textContent = '重启设备';
        }
        if (el.sgsLaterBtn) {
          el.sgsLaterBtn.textContent = '稍后';
          el.sgsLaterBtn.disabled = false;
        }
        showToast('小哥APP更新完成，请重启设备');
        return;
      } else if (data.stage === 'error') {
        sgsUpdating = false;
        setSgsStatus(data.message || '更新失败', 'error');
        if (el.sgsNowBtn) {
          el.sgsNowBtn.disabled = false;
          el.sgsNowBtn.textContent = '重试';
        }
        if (el.sgsLaterBtn) el.sgsLaterBtn.disabled = false;
        return;
      }
      if (data.active) {
        sgsPollTimer = setTimeout(pollSgsProgress, 400);
      }
    }).catch(function (error) {
      sgsUpdating = false;
      setSgsStatus(error.message, 'error');
      if (el.sgsNowBtn) el.sgsNowBtn.disabled = false;
      if (el.sgsLaterBtn) el.sgsLaterBtn.disabled = false;
    });
  }

  function startSgsUpdate() {
    if (sgsUpdating) return;
    sgsUpdating = true;
    if (el.sgsNowBtn) el.sgsNowBtn.disabled = true;
    if (el.sgsLaterBtn) el.sgsLaterBtn.disabled = true;
    if (el.sgsProgress) el.sgsProgress.style.display = '';
    if (el.sgsBar) el.sgsBar.style.width = '0%';
    setSgsStatus('准备下载小哥APP...', '');
    request('/api/sgs/update', 'POST', {}).then(function () {
      pollSgsProgress();
    }).catch(function (error) {
      sgsUpdating = false;
      setSgsStatus(error.message, 'error');
      if (el.sgsNowBtn) el.sgsNowBtn.disabled = false;
      if (el.sgsLaterBtn) el.sgsLaterBtn.disabled = false;
    });
  }

  function openSgsRebootModal(data) {
    if (!el.sgsModal) return;
    resetSgsModal(data);
    sgsRebootPending = true;
    if (el.sgsModalText) {
      el.sgsModalText.textContent = '小哥APP已更新到 ' + (data.reboot_version || data.current_version || '') + '，需要重启设备后生效。';
    }
    if (el.sgsProgress) el.sgsProgress.style.display = 'none';
    setSgsStatus('重启后生效', 'ok');
    if (el.sgsNowBtn) {
      el.sgsNowBtn.style.display = '';
      el.sgsNowBtn.disabled = false;
      el.sgsNowBtn.textContent = '重启设备';
    }
    if (el.sgsLaterBtn) {
      el.sgsLaterBtn.textContent = '稍后';
      el.sgsLaterBtn.disabled = false;
    }
    el.sgsModal.style.display = 'flex';
  }

  function checkSgsStatus(showMessage) {
    return request('/api/sgs/status').then(function (data) {
      if (data && data.reboot_required) {
        openSgsRebootModal(data);
      } else if (data && data.has_update) {
        openSgsModal(data);
      } else if (showMessage) {
        showToast(data && data.has_cache ? '小哥APP已是最新版本' : '暂无小哥更新信息，请先打开一次小哥');
      }
    }).catch(function (error) {
      if (showMessage) showToast(error.message, 'error');
    });
  }

  if (el.sgsUpdateBtn) {
    el.sgsUpdateBtn.addEventListener('click', function () {
      if (el.sgsUpdateBtn.disabled) return;
      checkSgsStatus(true);
    });
  }

  if (el.sgsNowBtn) {
    el.sgsNowBtn.addEventListener('click', function () {
      if (sgsRebootPending) {
        if (!confirm('确认重启整台设备？重启后小哥新版本和权限白名单才会生效。')) return;
        el.sgsNowBtn.disabled = true;
        request('/api/update/reboot', 'POST', {}).then(function () {
          setSgsStatus('正在重启设备...', '');
          showToast('正在重启...');
        }).catch(function (error) {
          el.sgsNowBtn.disabled = false;
          setSgsStatus(error.message, 'error');
        });
        return;
      }
      startSgsUpdate();
    });
  }
  if (el.sgsLaterBtn) {
    el.sgsLaterBtn.addEventListener('click', closeSgsModal);
  }

  if (el.updateBtn) {
    el.updateBtn.addEventListener('click', function () {
      if (el.updateBtn.disabled) return;
      if (updateMode === 'reboot') {
        doReboot(el.updateBtn);
      } else if (updateMode === 'apply') {
        doUpdateApply(el.updateBtn);
      } else {
        doUpdateCheck(el.updateBtn);
      }
    });
  }

  var pullStartY = 0;
  var pulling = false;
  var pullDistance = 0;
  var pullThreshold = 70;
  var refreshing = false;

  function atTop() {
    if (el.content && el.content.scrollTop > 0) return false;
    return (window.scrollY || document.documentElement.scrollTop || document.body.scrollTop || 0) <= 0;
  }

  function setPull(distance) {
    pullDistance = distance;
    if (!el.pull) {
      return;
    }
    if (distance <= 0) {
      el.pull.classList.remove('show');
      el.pull.style.transform = 'translate(-50%, -60px)';
      el.pull.textContent = '下拉刷新';
      return;
    }
    var y = Math.min(distance, 120) - 60;
    el.pull.classList.add('show');
    el.pull.style.transform = 'translate(-50%, ' + y + 'px)';
    el.pull.textContent = distance >= pullThreshold ? '松开刷新' : '下拉刷新';
  }

  document.addEventListener('touchstart', function (event) {
    if (refreshing || event.touches.length !== 1 || !atTop()) {
      pulling = false;
      return;
    }
    pulling = true;
    pullStartY = event.touches[0].clientY;
  }, { passive: true });

  document.addEventListener('touchmove', function (event) {
    if (!pulling || refreshing) {
      return;
    }
    var dy = event.touches[0].clientY - pullStartY;
    if (dy <= 0) {
      setPull(0);
      return;
    }
    if (event.cancelable) {
      event.preventDefault();
    }
    setPull(Math.min(dy * 0.5, 110));
  }, { passive: false });

  function endPull() {
    if (!pulling) {
      return;
    }
    pulling = false;
    if (pullDistance >= pullThreshold && !refreshing) {
      refreshing = true;
      if (el.pull) {
        el.pull.textContent = '刷新中';
        el.pull.classList.add('show');
        el.pull.style.transform = 'translate(-50%, 0)';
      }
      Promise.all([refresh(), refreshNotice()]).finally(function () {
        if (el.pull) {
          el.pull.textContent = '刷新完成';
        }
        setTimeout(function () {
          refreshing = false;
          setPull(0);
        }, 450);
      });
    } else {
      setPull(0);
    }
  }

  document.addEventListener('touchend', endPull, { passive: true });
  document.addEventListener('touchcancel', function () {
    pulling = false;
    setPull(0);
  }, { passive: true });

  var bounceStartY = 0;
  var bounceActive = false;
  var bounceDistance = 0;
  var bounceAtTop = false;
  var bounceAtBottom = false;

  function resetBounce() {
    if (!el.content) return;
    el.content.style.transition = 'transform 220ms ease-out';
    el.content.style.transform = 'translateY(0px)';
    bounceDistance = 0;
    setTimeout(function () {
      if (el.content && !bounceActive) el.content.style.transition = 'none';
    }, 240);
  }

  if (el.content) {
    el.content.addEventListener('touchstart', function (event) {
      if (event.touches.length !== 1) return;
      bounceAtTop = el.content.scrollTop <= 0;
      bounceAtBottom = (el.content.scrollTop + el.content.clientHeight) >= (el.content.scrollHeight - 1);
      if (!bounceAtTop && !bounceAtBottom) return;
      bounceStartY = event.touches[0].clientY;
      bounceActive = true;
      bounceDistance = 0;
      el.content.style.transition = 'none';
    }, { passive: true });

    el.content.addEventListener('touchmove', function (event) {
      if (!bounceActive || event.touches.length !== 1) return;
      var dy = event.touches[0].clientY - bounceStartY;
      if (bounceAtTop && dy > 0 && el.content.scrollTop <= 0) {
        bounceDistance = Math.min(dy * 0.3, 70);
        el.content.style.transform = 'translateY(' + bounceDistance + 'px)';
      } else if (bounceAtBottom && dy < 0 &&
          (el.content.scrollTop + el.content.clientHeight) >= (el.content.scrollHeight - 1)) {
        bounceDistance = -Math.min((-dy) * 0.3, 70);
        el.content.style.transform = 'translateY(' + bounceDistance + 'px)';
      } else if (bounceDistance !== 0) {
        bounceDistance = 0;
        el.content.style.transform = 'translateY(0px)';
      }
    }, { passive: true });

    el.content.addEventListener('touchend', function () {
      if (!bounceActive) return;
      bounceActive = false;
      resetBounce();
    }, { passive: true });

    el.content.addEventListener('touchcancel', function () {
      if (!bounceActive) return;
      bounceActive = false;
      resetBounce();
    }, { passive: true });
  }

  refresh();
  refreshNotice();
  setTimeout(function () { checkSgsStatus(false); }, 400);
  setInterval(refresh, 15000);
})();
