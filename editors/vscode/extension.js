// Lunetの言語サーバー（`lunet --language-server`）とVS Codeをつなぐ。追加のパッケージは使わない
const vscode = require('vscode');
const { spawn } = require('child_process');

const SELECTOR = [{ language: 'lunet', scheme: 'file' }, { language: 'lunet', scheme: 'untitled' }];
// 続けて打っている間は、変更をまとめて送る
const DELAY = 150;
const MAX_RESTARTS = 5;

/** 1つのサーバーとの通信。応答はidで対応づける */
class Connection {
    constructor(command, notified, closed) {
        this.waiting = new Map();
        this.next = 1;
        this.rest = Buffer.alloc(0);
        this.alive = true;
        this.process = spawn(command, ['--language-server'], { stdio: ['pipe', 'pipe', 'pipe'], windowsHide: true });
        this.errors = '';
        this.process.stdout.on('data', (data) => this.receive(data, notified));
        this.process.stderr.on('data', (data) => { this.errors = (this.errors + data).slice(-4000); });
        this.process.stdin.on('error', () => { });
        const end = (problem) => {
            if (!this.alive) return;
            this.alive = false;
            for (const { reject } of this.waiting.values()) reject(new Error('The Lunet language server stopped'));
            this.waiting.clear();
            closed(problem);
        };
        this.process.on('error', (error) => end(error));
        this.process.on('exit', () => end(null));
    }

    receive(data, notified) {
        this.rest = Buffer.concat([this.rest, data]);
        while (true) {
            const head = this.rest.indexOf('\r\n\r\n');
            if (head < 0) return;
            const size = /content-length: *(\d+)/i.exec(this.rest.toString('latin1', 0, head));
            const end = head + 4 + Number(size ? size[1] : 0);
            if (this.rest.length < end) return;
            const text = this.rest.toString('utf8', head + 4, end);
            this.rest = this.rest.subarray(end);
            if (!size) continue;
            const message = JSON.parse(text);
            if (message.method) { notified(message); continue; }
            const waiting = this.waiting.get(message.id);
            this.waiting.delete(message.id);
            if (waiting && message.error) waiting.reject(new Error(message.error.message));
            else if (waiting) waiting.resolve(message.result);
        }
    }

    send(message) {
        if (!this.alive) return;
        const body = Buffer.from(JSON.stringify({ jsonrpc: '2.0', ...message }), 'utf8');
        this.process.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
        this.process.stdin.write(body);
    }

    notify(method, params) { this.send({ method, params }); }

    request(method, params) {
        if (!this.alive) return Promise.reject(new Error('The Lunet language server is not running'));
        const id = this.next++;
        return new Promise((resolve, reject) => {
            this.waiting.set(id, { resolve, reject });
            this.send({ id, method, params });
        });
    }
}

const toRange = (range) => new vscode.Range(range.start.line, range.start.character, range.end.line, range.end.character);
const toLocation = (location) => new vscode.Location(vscode.Uri.parse(location.uri), toRange(location.range));

/** `{ uri: [{ range, newText }] }` から、ファイルをまたぐ変更を作る */
function toEdit(changes) {
    const edit = new vscode.WorkspaceEdit();
    for (const [uri, edits] of Object.entries(changes)) for (const each of edits) edit.replace(vscode.Uri.parse(uri), toRange(each.range), each.newText);
    return edit;
}

function toSymbol(symbol) {
    const result = new vscode.DocumentSymbol(symbol.name, symbol.detail, symbol.kind - 1, toRange(symbol.range), toRange(symbol.selectionRange));
    result.children = symbol.children.map(toSymbol);
    return result;
}

class Client {
    constructor(context) {
        this.diagnostics = vscode.languages.createDiagnosticCollection('lunet');
        this.output = vscode.window.createOutputChannel('Lunet');
        this.timers = new Map();
        this.restarts = 0;
        this.stopped = false;
        context.subscriptions.push(this.diagnostics, this.output);
        this.start();
    }

    start() {
        const command = vscode.workspace.getConfiguration('lunet').get('path') || 'lunet';
        this.output.appendLine(`Starting ${command} --language-server`);
        const connection = new Connection(command, (message) => this.notified(message), (problem) => this.closed(connection, problem));
        this.connection = connection;
        const folder = vscode.workspace.workspaceFolders?.[0];
        connection.request('initialize', { processId: process.pid, rootUri: folder ? folder.uri.toString() : null, capabilities: {} }).then(() => {
            connection.notify('initialized', {});
            for (const document of vscode.workspace.textDocuments) this.opened(document);
        }, () => { });
    }

    closed(connection, problem) {
        if (this.stopped || connection !== this.connection) return;
        this.diagnostics.clear();
        if (connection.errors) this.output.appendLine(connection.errors.trim());
        if (problem) {
            this.output.appendLine(String(problem));
            vscode.window.showErrorMessage('Cannot start the Lunet language server. Set "lunet.path" to where bin/lunet is.');
        } else if (this.restarts < MAX_RESTARTS) {
            this.restarts++;
            this.start();
        } else vscode.window.showErrorMessage('The Lunet language server stopped too often. See the output "Lunet".');
    }

    restart() {
        this.restarts = 0;
        const old = this.connection;
        this.connection = null;
        if (old) this.end(old);
        this.start();
    }

    end(connection) {
        connection.request('shutdown', null).then(() => connection.notify('exit', null), () => { });
        setTimeout(() => { if (connection.alive) connection.process.kill(); }, 1000).unref();
    }

    dispose() {
        this.stopped = true;
        for (const timer of this.timers.values()) clearTimeout(timer);
        if (this.connection) this.end(this.connection);
    }

    notified(message) {
        if (message.method !== 'textDocument/publishDiagnostics') return;
        this.diagnostics.set(vscode.Uri.parse(message.params.uri), message.params.diagnostics.map((each) => {
            const result = new vscode.Diagnostic(toRange(each.range), each.message, vscode.DiagnosticSeverity.Error);
            result.source = each.source;
            return result;
        }));
    }

    handles(document) { return document.languageId === 'lunet' && SELECTOR.some((each) => each.scheme === document.uri.scheme); }

    opened(document) {
        if (!this.handles(document)) return;
        this.connection.notify('textDocument/didOpen', {
            textDocument: { uri: document.uri.toString(), languageId: 'lunet', version: document.version, text: document.getText() }
        });
    }

    changed(document) {
        if (!this.handles(document)) return;
        const key = document.uri.toString();
        clearTimeout(this.timers.get(key));
        this.timers.set(key, setTimeout(() => this.flush(document), DELAY));
    }

    /** まだ送っていない変更を送る。尋ねる前には、必ず最新にする */
    flush(document) {
        const key = document.uri.toString();
        if (!this.timers.has(key)) return;
        clearTimeout(this.timers.get(key));
        this.timers.delete(key);
        this.connection.notify('textDocument/didChange', {
            textDocument: { uri: key, version: document.version }, contentChanges: [{ text: document.getText() }]
        });
    }

    closedDocument(document) {
        if (!this.handles(document)) return;
        const key = document.uri.toString();
        clearTimeout(this.timers.get(key));
        this.timers.delete(key);
        this.connection.notify('textDocument/didClose', { textDocument: { uri: key } });
    }

    async ask(method, document, position, more) {
        try {
            return await this.demand(method, document, position, more);
        } catch (error) {
            this.output.appendLine(`${method}: ${error.message}`);
            return null;
        }
    }

    /** 断られたら、その理由の例外になる */
    demand(method, document, position, more) {
        for (const each of vscode.workspace.textDocuments) if (this.handles(each)) this.flush(each);
        const params = { textDocument: { uri: document.uri.toString() }, ...more };
        if (position) params.position = { line: position.line, character: position.character };
        return this.connection.request('textDocument/' + method, params);
    }
}

function providers(client) {
    const languages = vscode.languages;
    return [
        languages.registerCompletionItemProvider(SELECTOR, {
            async provideCompletionItems(document, position, token, context) {
                const more = { context: { triggerKind: (context?.triggerKind ?? 0) + 1, triggerCharacter: context?.triggerCharacter } };
                return (await client.ask('completion', document, position, more) || []).map((each) => {
                    const item = new vscode.CompletionItem(each.label, each.kind - 1);
                    item.detail = each.detail;
                    item.sortText = each.sortText;
                    item.documentation = each.documentation;
                    if (each.textEdit) {
                        item.range = toRange(each.textEdit.range);
                        item.insertText = each.textEdit.newText;
                    }
                    return item;
                });
            }
        }, '.', '"', '/'),
        languages.registerHoverProvider(SELECTOR, {
            async provideHover(document, position) {
                const found = await client.ask('hover', document, position);
                return found && new vscode.Hover(new vscode.MarkdownString(found.contents.value), toRange(found.range));
            }
        }),
        languages.registerDefinitionProvider(SELECTOR, {
            async provideDefinition(document, position) {
                const found = await client.ask('definition', document, position);
                return found && toLocation(found);
            }
        }),
        languages.registerReferenceProvider(SELECTOR, {
            async provideReferences(document, position, context) {
                const more = { context: { includeDeclaration: context.includeDeclaration } };
                return (await client.ask('references', document, position, more) || []).map(toLocation);
            }
        }),
        languages.registerRenameProvider(SELECTOR, {
            async prepareRename(document, position) {
                const found = await client.ask('prepareRename', document, position);
                if (!found) throw new Error('This name cannot be changed');
                return toRange(found);
            },
            async provideRenameEdits(document, position, newName) {
                return toEdit((await client.demand('rename', document, position, { newName })).changes);
            }
        }),
        languages.registerCodeActionsProvider(SELECTOR, {
            async provideCodeActions(document, range, context) {
                const diagnostics = context.diagnostics.filter((each) => each.source === 'lunet');
                if (!diagnostics.length) return [];
                const plain = (each) => ({ range: { start: each.range.start, end: each.range.end }, message: each.message });
                const found = await client.ask('codeAction', document, null, { range, context: { diagnostics: diagnostics.map(plain) } });
                return (found || []).map((each) => {
                    const action = new vscode.CodeAction(each.title, vscode.CodeActionKind.QuickFix);
                    action.edit = toEdit(each.edit.changes);
                    return action;
                });
            }
        }, { providedCodeActionKinds: [vscode.CodeActionKind.QuickFix] }),
        languages.registerDocumentSymbolProvider(SELECTOR, {
            async provideDocumentSymbols(document) { return (await client.ask('documentSymbol', document) || []).map(toSymbol); }
        }),
        languages.registerDocumentFormattingEditProvider(SELECTOR, {
            async provideDocumentFormattingEdits(document) {
                return (await client.ask('formatting', document) || []).map((each) => vscode.TextEdit.replace(toRange(each.range), each.newText));
            }
        }),
        languages.registerSignatureHelpProvider(SELECTOR, {
            async provideSignatureHelp(document, position) {
                const found = await client.ask('signatureHelp', document, position);
                if (!found) return null;
                const help = new vscode.SignatureHelp();
                help.signatures = found.signatures.map((each) => {
                    const signature = new vscode.SignatureInformation(each.label, each.documentation);
                    signature.parameters = each.parameters.map((parameter) => new vscode.ParameterInformation(parameter.label));
                    return signature;
                });
                help.activeSignature = found.activeSignature;
                help.activeParameter = found.activeParameter;
                return help;
            }
        }, '(', ',')
    ];
}

let client = null;

function activate(context) {
    client = new Client(context);
    const workspace = vscode.workspace;
    context.subscriptions.push(
        workspace.onDidOpenTextDocument((document) => client.opened(document)),
        workspace.onDidChangeTextDocument((event) => client.changed(event.document)),
        workspace.onDidCloseTextDocument((document) => client.closedDocument(document)),
        workspace.onDidChangeConfiguration((event) => { if (event.affectsConfiguration('lunet.path')) client.restart(); }),
        vscode.commands.registerCommand('lunet.restart', () => client.restart()),
        ...providers(client));
}

function deactivate() { if (client) client.dispose(); }

// currentは試験で使う
module.exports = { activate, deactivate, current: () => client };
