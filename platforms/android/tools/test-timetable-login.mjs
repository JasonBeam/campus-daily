import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../app/src/main/assets/TimetableLogin.js', import.meta.url), 'utf8');
const location = new URL('https://cas.gdbtu.edu.cn/cas/login');
const shown = { getClientRects: () => [1], isConnected: true, dispatchEvent: () => {} };
let clicks = 0;
class Field {
    constructor(name) { Object.assign(this, shown, { name, placeholder: '' }); }
    set value(next) { this.savedValue = next; }
}
const user = new Field('username');
const secret = new Field('password');
const button = { ...shown, getAttribute: name => name === 'type' ? 'submit' : null, click: () => clicks++ };
let challengeVisible = false;
const document = {
    querySelectorAll(selector) {
        if (selector === 'input[type=password]') return [secret];
        if (selector.startsWith('input[autocomplete=username]')) return [user];
        if (selector.startsWith('button,')) return [button];
        if (selector.startsWith('input[autocomplete=one-time-code]') && challengeVisible) return [shown];
        return [];
    }
};
secret.closest = () => null;
const browser = {
    location, document, URL, username: user, password: secret, HTMLInputElement: Field,
    getComputedStyle: () => ({ visibility: 'visible' }), Event: class {}, setTimeout: callback => callback()
};
const inspect = `((savedUsername, savedPassword) => { ${source} })`;

assert.equal(runInNewContext(`${inspect}()`, browser), 'login');
assert.equal(clicks, 0);
assert.equal(secret.savedValue, undefined);

challengeVisible = true;
assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, browser), 'verification');
assert.equal(clicks, 0);

challengeVisible = false;
assert.equal(runInNewContext(`${inspect}('example-user', 'example-password')`, browser), 'submitted');
assert.equal(user.savedValue, 'example-user');
assert.equal(secret.savedValue, 'example-password');
assert.equal(clicks, 1);
