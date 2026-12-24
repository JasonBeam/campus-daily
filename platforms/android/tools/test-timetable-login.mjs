import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../app/src/main/assets/TimetableLogin.js', import.meta.url), 'utf8');
const shown = { getClientRects: () => [1], isConnected: true, dispatchEvent: () => {} };
class Field {
    constructor(name) { Object.assign(this, shown, { name, placeholder: '' }); }
    set value(next) { this.savedValue = next; }
}
const inspect = `((savedUsername, savedPassword) => { ${source} })`;

function makeBrowser(urlString, { challengeVisible = false, formAction = null, failOnDomQuery = false } = {}) {
    let clicks = 0;
    const user = new Field('username');
    const secret = new Field('password');
    const form = formAction ? { getAttribute: name => name === 'action' ? formAction : null } : null;
    if (form) secret.form = form;
    const button = {
        ...shown,
        form,
        getAttribute: name => name === 'type' ? 'submit' : null,
        click: () => clicks++
    };
    let domQueries = 0;
    const document = {
        querySelectorAll(selector) {
            domQueries++;
            if (failOnDomQuery) throw new Error('DOM should not be queried on untrusted route');
            if (selector === 'input[type=password]') return [secret];
            if (selector.startsWith('input[autocomplete=username]')) return [user];
            if (selector.startsWith('button,')) return [button];
            if (selector.startsWith('input[autocomplete=one-time-code]') && challengeVisible) return [shown];
            return [];
        }
    };
    secret.closest = () => null;
    return {
        browser: {
            location: new URL(urlString),
            document,
            URL,
            username: user,
            password: secret,
            HTMLInputElement: Field,
            getComputedStyle: () => ({ visibility: 'visible' }),
            Event: class {},
            setTimeout: callback => callback()
        },
        user,
        secret,
        getClicks: () => clicks,
        getDomQueries: () => domQueries
    };
}

// 1. Direct CAS login: inspect, challenge, submit
{
    const ctx = makeBrowser('https://cas.gdbtu.edu.cn/cas/login');
    assert.equal(runInNewContext(`${inspect}()`, ctx.browser), 'login');
    assert.equal(ctx.getClicks(), 0);
    assert.equal(ctx.secret.savedValue, undefined);

    const challenged = makeBrowser('https://cas.gdbtu.edu.cn/cas/login', { challengeVisible: true });
    assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, challenged.browser), 'verification');
    assert.equal(challenged.getClicks(), 0);

    assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, ctx.browser), 'submitted');
    assert.equal(ctx.user.savedValue, 'example-user');
    assert.equal(ctx.secret.savedValue, 'example-password');
    assert.equal(ctx.getClicks(), 1);
}

// 2. Trusted WebVPN login and pinned CAS proxy login
const casProxyHex = Array.from('wrdvpnisthebest!', ch => ch.charCodeAt(0).toString(16).padStart(2, '0')).join('') +
    'f3f652d220346a446b468ca88d1b203b';
for (const allowedUrl of [
    'https://vpn.gdbtu.edu.cn/login',
    `https://vpn.gdbtu.edu.cn/https/${casProxyHex}/cas/login`
]) {
    const ctx = makeBrowser(allowedUrl);
    assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, ctx.browser), 'submitted', allowedUrl);
    assert.equal(ctx.getClicks(), 1, allowedUrl);
}

// 3. Untrusted proxied paths must be rejected BEFORE touching the DOM
for (const blockedUrl of [
    'https://vpn.gdbtu.edu.cn/https-8443/deadbeef/login',
    'https://vpn.gdbtu.edu.cn/http-8080/deadbeef/',
    'https://vpn.gdbtu.edu.cn/ws/foo',
    'https://vpn.gdbtu.edu.cn/wss/foo',
    'https://vpn.gdbtu.edu.cn/wss-8443/foo',
    'https://vpn.gdbtu.edu.cn/https/deadbeef/cas/login',
    'https://vpn.gdbtu.edu.cn//https/deadbeef/login',
    'https://evil.example.com/cas/login'
]) {
    const ctx = makeBrowser(blockedUrl, { failOnDomQuery: true });
    assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, ctx.browser), 'other', blockedUrl);
    assert.equal(ctx.getDomQueries(), 0, blockedUrl);
    assert.equal(ctx.getClicks(), 0, blockedUrl);
}

// 4. Form action targeting a proxied port/websocket route is rejected by sameRoute
for (const badAction of ['/https-8443/deadbeef/submit', '/http-8080/steal', '/ws/steal', '/wss-443/steal']) {
    const ctx = makeBrowser('https://vpn.gdbtu.edu.cn/login', { formAction: badAction });
    assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, ctx.browser), 'unsupported', badAction);
    assert.equal(ctx.getClicks(), 0, badAction);
}
