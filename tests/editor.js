// VS Code拡張（editors/vscode/extension.js）を、VS Codeの代わりの小さな模型で動かして確かめる。
//   node tests/editor.js bin/lunet
const Module = require('module');
const path = require('path');
const assert = require('assert');
const { pathToFileURL } = require('url');

const lunet = path.resolve(process.argv[2] || 'bin/lunet');
const handlers = {};
const providers = {};
const shown = new Map();
const messages = [];
const on = (name) => (handler) => { handlers[name] = handler; return { dispose() { } }; };
const provide = (name) => (selector, provider) => { providers[name] = provider; return { dispose() { } }; };
const plain = (...names) => class { constructor(...values) { names.forEach((name, i) => { this[name] = values[i]; }); } };

class Range { constructor(a, b, c, d) { this.start = { line: a, character: b }; this.end = { line: c, character: d }; } }

const uri = (text) => ({ scheme: text.split(':')[0], toString: () => text });
const documents = [];
const vscode = {
    Range, Location: plain('uri', 'range'), DocumentSymbol: plain('name', 'detail', 'kind', 'range', 'selectionRange'),
    Diagnostic: plain('range', 'message', 'severity'), CompletionItem: plain('label', 'kind'), Hover: plain('contents', 'range'),
    MarkdownString: plain('value'), SignatureHelp: plain(), SignatureInformation: plain('label', 'documentation'),
    ParameterInformation: plain('label'), TextEdit: { replace: (range, text) => ({ range, text }) }, DiagnosticSeverity: { Error: 0 },
    Uri: { parse: uri }, CodeAction: plain('title', 'kind'), CodeActionKind: { QuickFix: 'quickfix' },
    WorkspaceEdit: class { constructor() { this.all = []; } replace(at, range, text) { this.all.push([at.toString(), range, text]); } },
    commands: { registerCommand: (name, run) => { handlers[name] = run; return { dispose() { } }; } },
    window: {
        createOutputChannel: () => ({ appendLine() { }, dispose() { } }),
        showErrorMessage: (text) => messages.push(text)
    },
    workspace: {
        workspaceFolders: [{ uri: uri(pathToFileURL(path.resolve(__dirname, '..', 'stdlib')).href) }],
        textDocuments: documents, getConfiguration: () => ({ get: () => lunet }),
        onDidOpenTextDocument: on('open'), onDidChangeTextDocument: on('change'), onDidCloseTextDocument: on('close'),
        onDidChangeConfiguration: on('configuration')
    },
    languages: {
        createDiagnosticCollection: () => ({ set: (at, list) => shown.set(at.toString(), list), clear: () => shown.clear(), dispose() { } }),
        registerCompletionItemProvider: provide('completion'), registerHoverProvider: provide('hover'),
        registerDefinitionProvider: provide('definition'), registerReferenceProvider: provide('references'),
        registerDocumentSymbolProvider: provide('symbols'), registerDocumentFormattingEditProvider: provide('formatting'),
        registerSignatureHelpProvider: provide('help'), registerRenameProvider: provide('rename'),
        registerCodeActionsProvider: provide('actions')
    }
};
const load = Module._load;
Module._load = (name, ...rest) => name === 'vscode' ? vscode : load(name, ...rest);
const extension = require(path.resolve(__dirname, '../editors/vscode/extension.js'));

const name = 'untitled:a.ln';
const document = { uri: uri(name), languageId: 'lunet', version: 1, text: '', getText() { return this.text; } };
/** 中身を変える。`|` はカーソル */
function type(text) {
    const at = text.indexOf('|');
    document.text = text.replace('|', '');
    document.version++;
    handlers.change({ document });
    const before = text.slice(0, Math.max(at, 0)).split('\n');
    return { line: before.length - 1, character: before[before.length - 1].length };
}
async function until(test) {
    for (let i = 0; i < 200; i++) {
        if (test()) return;
        await new Promise((resolve) => setTimeout(resolve, 20));
    }
    throw new Error('Nothing happened in time');
}

async function main() {
    const context = { subscriptions: [] };
    document.text = 'val x = 1 + y\n';
    documents.push(document);
    extension.activate(context);
    await until(() => shown.get(name)?.length === 1);
    assert.strictEqual(shown.get(name)[0].message, 'Unknown variable: y');
    assert.deepStrictEqual(shown.get(name)[0].range, new Range(0, 12, 0, 13));

    type('/** 面積 */\nfn area(w: Int, h: Int): Int = w * h\nprint(area(1, 2))\n');
    await until(() => shown.get(name)?.length === 0);
    const source = '/** 面積 */\nfn area(w: Int, h: Int): Int = w * h\nval s = "😀" + "a".|\n';
    const items = await providers.completion.provideCompletionItems(document, type(source));
    assert(items.some((item) => item.label === 'uppercase' && item.detail === 'uppercase(): String' && item.kind === 1));
    const at = type('/** 面積 */\nfn area(w: Int, h: Int): Int = w * h\nprint(ar|ea(1, 2))\n');
    const hover = await providers.hover.provideHover(document, at);
    assert.strictEqual(hover.contents.value, '```lunet\nfn area(w: Int, h: Int): Int\n```\n\n面積');
    const definition = await providers.definition.provideDefinition(document, at);
    assert.deepStrictEqual([definition.uri.toString(), definition.range], [name, new Range(1, 3, 1, 7)]);
    assert.strictEqual((await providers.references.provideReferences(document, at, { includeDeclaration: true })).length, 2);
    assert.strictEqual((await providers.references.provideReferences(document, at, { includeDeclaration: false })).length, 1);
    assert.deepStrictEqual((await providers.symbols.provideDocumentSymbols(document)).map((each) => [each.name, each.kind]), [['area', 11]]);
    assert.deepStrictEqual(await providers.rename.prepareRename(document, at), new Range(2, 6, 2, 10));
    assert.deepStrictEqual((await providers.rename.provideRenameEdits(document, at, 'size')).all,
        [[name, new Range(1, 3, 1, 7), 'size'], [name, new Range(2, 6, 2, 10), 'size']]);
    await assert.rejects(providers.rename.provideRenameEdits(document, at, 'val'), /'val' cannot be a name/);
    await assert.rejects(providers.rename.prepareRename(document, type('print(1)|\n')), /cannot be changed/);
    const help = await providers.help.provideSignatureHelp(document, type('fn area(w: Int, h: Int): Int = w * h\nprint(area(1, |'));
    assert.deepStrictEqual([help.signatures[0].parameters[1].label, help.activeParameter], ['h: Int', 1]);
    type('val x=1\n');
    assert.strictEqual((await providers.formatting.provideDocumentFormattingEdits(document))[0].text, 'val x = 1\n');

    // 保存する場所のあるファイルでは、import のファイル名と、足りない import を教える
    const other = { ...document, uri: uri(pathToFileURL(path.resolve(__dirname, '..', 'stdlib', 'new.ln')).href), text: 'import "fi' };
    documents.push(other);
    handlers.open(other);
    const files = await providers.completion.provideCompletionItems(other, { line: 0, character: 10 }, null, { triggerKind: 0 });
    const item = files.find((each) => each.label === 'files.ln');
    assert.deepStrictEqual([item.range, item.insertText], [new Range(0, 8, 0, 10), 'files.ln']);
    shown.clear();
    other.text = 'print(readFile("a"))\n';
    handlers.change({ document: other });
    await until(() => shown.get(other.uri.toString())?.length === 1);
    const actions = await providers.actions.provideCodeActions(other, null, { diagnostics: shown.get(other.uri.toString()) });
    assert.deepStrictEqual(actions.map((each) => [each.title, each.edit.all[0][2]]), [['Add import "files.ln"', 'import "files.ln"\n']]);
    handlers.close(other);
    documents.pop();

    // 止まったら起動し直して、開いているファイルを伝え直す
    type('print(z)\n');
    await until(() => shown.get(name)?.length === 1);
    handlers['lunet.restart']();
    shown.clear();
    await until(() => shown.get(name)?.length === 1);
    assert.strictEqual(shown.get(name)[0].message, 'Unknown variable: z');
    shown.clear();
    extension.current().connection.process.kill();
    await until(() => shown.get(name)?.length === 1);
    handlers.close(document);
    await until(() => shown.get(name)?.length === 0);
    assert.deepStrictEqual(messages, []);
    extension.deactivate();
    console.log('The editor extension works');
}

main().catch((error) => {
    console.error(error);
    process.exit(1);
});
