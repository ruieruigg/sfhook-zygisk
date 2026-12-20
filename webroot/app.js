(function () {
  'use strict';

  var API_BASE = (location.protocol === 'http:' && location.port === '8787')
    ? ''
    : 'http://127.0.0.1:8787';
  var TOKEN = window.SFHOOK_WEBUI_TOKEN || '';
  var licensed = false;

  var el = {
    status: document.getElementById('status'),
    version: document.getElementById('version'),
    device: document.getElementById('device'),
    card: document.getElementById('card'),
    remain: document.getElementById('remain'),
    cardInput: document.getElementById('cardInput'),
    activate: document.getElementById('activateBtn'),
    unbind: document.getElementById('unbindBtn'),
    enabled: document.getElementById('enabled'),
    debugLog: document.getElementById('debugLog'),
    logSize: document.getElementById('logSize'),
    logActions: document.getElementById('logActions'),
    exportLog: document.getElementById('exportLogBtn'),
    clearLog: document.getElementById('clearLogBtn'),
    notice: document.getElementById('notice'),
    message: document.getElementById('message'),
    refresh: document.getElementById('refreshBtn'),
    updateMsg: document.getElementById('updateMsg'),
    updateLog: document.getElementById('updateLog'),
    updateBtn: document.getElementById('updateBtn'),
    updateProgress: document.getElementById('updateProgress'),
    updateBar: document.getElementById('updateBar'),
    pull: document.getElementById('pullIndicator'),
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
    if (data.licensed) {
      el.status.textContent = '已授权';
      el.status.className = 'status ok';
    } else {
      el.status.textContent = '未授权';
      el.status.className = 'status off';
    }
    el.enabled.checked = licensed && data.enabled !== false;
    el.enabled.disabled = false;
    if (el.debugLog) el.debugLog.checked = !!data.debug_log;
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
      el.status.textContent = '离线';
      el.status.className = 'status off';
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
      setMessage('激活成功', 'ok');
      el.cardInput.value = '';
    }).catch(function (error) {
      setMessage(error.message, 'error');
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

  if (el.exportLog) {
    el.exportLog.addEventListener('click', function () {
      withBusy(el.exportLog, fetch(API_BASE + '/api/log/export', {
        method: 'GET',
        headers: { 'X-SFHOOK-Token': TOKEN },
        cache: 'no-store'
      }).then(function (response) {
        if (!response.ok) {
          return response.text().then(function (text) {
            var msg = 'HTTP ' + response.status;
            try { msg = JSON.parse(text).message || msg; } catch (e) {}
            throw new Error(msg);
          });
        }
        var cd = response.headers.get('Content-Disposition') || '';
        var m = /filename="?([^";]+)"?/.exec(cd);
        var name = m ? m[1] : ('sfhook-log-' + Date.now() + '.txt');
        return response.blob().then(function (blob) {
          var url = URL.createObjectURL(blob);
          var a = document.createElement('a');
          a.href = url;
          a.download = name;
          document.body.appendChild(a);
          a.click();
          a.remove();
          setTimeout(function () { URL.revokeObjectURL(url); }, 1000);
          showToast('日志已导出');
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

  function setUpdateMessage(text, kind) {
    if (!el.updateMsg) return;
    el.updateMsg.textContent = text || '';
    el.updateMsg.title = text || '';
    el.updateMsg.className = 'message update-msg' + (kind ? ' ' + kind : '');
  }

  function showUpdateLog(text) {
    if (!el.updateLog) return;
    if (!text) {
      el.updateLog.style.display = 'none';
      el.updateLog.textContent = '';
      return;
    }
    el.updateLog.style.display = '';
    el.updateLog.textContent = text;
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
        setUpdateButton('检查更新', false);
        setUpdateMessage('已是最新版本', 'ok');
      }
    }).catch(function (error) {
      btn.disabled = false;
      setUpdateMessage(error.message, 'error');
      if (updateMode === 'apply') {
        setUpdateButton('立即更新', true);
      } else {
        setUpdateButton('检查更新', false);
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

  el.refresh.addEventListener('click', function () {
    withBusy(el.refresh, refresh().then(function () {
      refreshNotice();
    }));
  });

  var pullStartY = 0;
  var pulling = false;
  var pullDistance = 0;
  var pullThreshold = 70;
  var refreshing = false;

  function atTop() {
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

  refresh();
  refreshNotice();
  setInterval(refresh, 15000);
})();
