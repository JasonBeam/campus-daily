const vpnProxiedPrefix = /^\/+(?:https?|wss?)(?:-\d+)?(?:\/|$)/i;
const wrdvpnIvHex = Array.from('wrdvpnisthebest!', ch => ch.charCodeAt(0).toString(16).padStart(2, '0')).join('');
const casProxyHex = wrdvpnIvHex + 'f3f652d220346a446b468ca88d1b203b';
const casProxy = location.hostname === 'vpn.gdbtu.edu.cn' &&
    new RegExp('^/https/' + casProxyHex + '/cas/login/?$', 'i').test(location.pathname);
const casDirect = location.hostname === 'cas.gdbtu.edu.cn' && /^\/cas\/login\/?$/.test(location.pathname);
const vpnLogin = location.hostname === 'vpn.gdbtu.edu.cn' && !vpnProxiedPrefix.test(location.pathname);
const trustedLogin = location.protocol === 'https:' && !location.port && (casProxy || casDirect || vpnLogin);
if (!trustedLogin) return 'other';

const shown = element => element && element.getClientRects().length && getComputedStyle(element).visibility !== 'hidden';
const secret = Array.from(document.querySelectorAll('input[type=password]')).find(shown);
const visibleInput = selector => Array.from(document.querySelectorAll(selector)).some(shown);
const challenge = visibleInput('input[autocomplete=one-time-code], input[name*=captcha i], input[id*=captcha i], input[name*=otp i], input[name*=verifycode i], input[name=code i], input[id=code i], input[placeholder*=验证码], iframe[src*=captcha i]');
const rejected = Array.from(document.querySelectorAll('#loginError1,#loginError2,#msg,.errors,.alert-danger,.error-msg,#errormsg,.tip-err,.el-message--error,.el-form-item__error'))
    .some(element => shown(element) && /错误|失败|锁定|无效|验证码|过期|异常/.test(element.textContent));
if (challenge) return 'verification';
if (rejected) return 'rejected';
if (!secret) return 'other';
if (typeof savedPassword !== 'string') return 'login';

const scope = secret.closest('form') || document;
const account = Array.from(scope.querySelectorAll('input[autocomplete=username],input[name=username],input[id=username],input[name=account],input[type=text],input[type=tel],input:not([type])'))
    .find(field => shown(field) && !field.disabled && !/captcha|验证码|动态/i.test(field.placeholder + field.name));
const button = Array.from(scope.querySelectorAll('button,input[type=submit],input[type=button],.login-btn,[role=button]'))
    .find(item => shown(item) && (item.getAttribute('type') === 'submit' || item.id === 'login-submit' || item.name === 'button' || /^(登\s*录|sign in|login)$/i.test((item.value || item.textContent || '').trim())));
if (!account || !button) return 'unsupported';
const form = secret.form || button.form;
if (form) {
    const action = new URL(button.getAttribute('formaction') || form.getAttribute('action') || location.href, location.href);
    const sameRoute = casProxy ? action.pathname.startsWith(location.pathname.split('/').slice(0, 4).join('/') + '/') : !vpnProxiedPrefix.test(action.pathname);
    if (action.origin !== location.origin || !sameRoute) return 'unsupported';
}
const setValue = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
for (const [input, value] of [[account, savedUsername], [secret, savedPassword]]) {
    setValue.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
    input.dispatchEvent(new Event('change', { bubbles: true }));
}
setTimeout(() => {
    if (secret.isConnected && button.isConnected && !button.disabled) button.click();
}, 100);
return 'submitted';
