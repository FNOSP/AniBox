/**
 * FNOS Authx 签名生成插件
 * 在主进程生成 Authx 签名（需要 Node.js crypto），
 * 通过 IPC 暴露给 preload，渲染进程自行 fetch（带 cookie 鉴权）。
 */
import { registerHandler } from '../core/ipcHandler';
import { getMd5, generateRandomDigits } from '../../../modules/fn_api/request';

const API_KEY = '<REDACTED_FN_AUTHX_KEY>';
const API_SECRET = '<REDACTED_FN_AUTHX_SECRET>';

function genFnAuthx(url: string, data?: any): string {
    const nonce = generateRandomDigits();
    const timestamp = Date.now();
    const dataJson = data ? JSON.stringify(data) : '';
    const dataJsonMd5 = getMd5(dataJson);
    const signStr = [API_KEY, url, nonce, timestamp.toString(), dataJsonMd5, API_SECRET].join('_');
    return `nonce=${nonce}&timestamp=${timestamp}&sign=${getMd5(signStr)}`;
}

async function handleGenAuthx(_event: any, url: string, data?: any): Promise<string> {
    return genFnAuthx(url, data);
}

function init(): void {
    registerHandler('fnos-gen-authx', handleGenAuthx, { useHandle: true });
}

export { init };
