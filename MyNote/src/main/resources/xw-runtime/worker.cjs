'use strict';
// Acorn only parses source. No plugin code is ever handed to node:vm, eval,
// require, Function or another JS compiler. This interpreter walks data.
const { parse } = require('./acorn.cjs');
const fs = require('node:fs');
const operations = {
  '+' : (a,b) => a + b, '-' : (a,b) => a - b, '*' : (a,b) => a * b,
  '/' : (a,b) => a / b, '%' : (a,b) => a % b, '**': (a,b) => a ** b,
  '>' : (a,b) => a > b, '<' : (a,b) => a < b,
  '>=': (a,b) => a >= b, '<=': (a,b) => a <= b,
  '===': (a,b) => a === b, '!==': (a,b) => a !== b,
  '==': (a,b) => a == b, '!=': (a,b) => a != b
};
const unary = { '!': a => !a, '+': a => +a, '-': a => -a, typeof: a => typeof a };
const staticMethods = {
  JSON: ['parse','stringify'], Object: ['keys','values','entries','hasOwn'],
  Array: ['isArray'], Math: ['max','min','abs','floor','round','ceil','sqrt','pow','trunc']
};
const conversions = { String, Number, Boolean, parseInt, parseFloat, encodeURIComponent };
const strings = ['trim','trimStart','trimEnd','toLowerCase','toUpperCase','startsWith','endsWith',
  'includes','indexOf','slice','substring','split','replace','replaceAll','charAt','at','normalize'];
const arrays = ['join','slice','indexOf','includes','at','reverse','push','pop','shift','sort','concat'];
const callbacks = ['map','filter','reduce','some','every','find','findIndex','forEach'];
const forbidden = new Set(['constructor','prototype','__proto__','arguments','eval','globalThis','require','process']);
const functions = new Map();
const constants = new Map([['undefined',undefined]]);
let budget = 300000;

function fail(node, message) {
  throw new Error((node?.loc ? '第 ' + node.loc.start.line + ' 行：' : '') + message);
}
function check(node, condition, message = '不支持此语法') {
  if (!condition) fail(node, message);
}
function key(node, name) {
  check(node, ['number','string'].includes(typeof name) && !forbidden.has(String(name)), '属性名不可用');
  return String(name);
}
function declare(node, scope) {
  check(node, node?.type === 'Identifier');
  scope.add(key(node, node.name));
}

// Validate the complete tree, including untaken branches. Function values
// are not plugin data: callback syntax is accepted only at selected call sites.
function validate(node, scope) {
  const visit = n => validate(n, scope);
  switch (node.type) {
    case 'BlockStatement': {
      const local = new Set(scope);
      for (const statement of node.body) validate(statement,local);
      break;
    }
    case 'VariableDeclaration':
      check(node, ['let','const'].includes(node.kind), '请用 let 或 const');
      for (const item of node.declarations) {
        if (item.init) visit(item.init);
        declare(item.id,scope);
      }
      break;
    case 'IfStatement':
      visit(node.test); visit(node.consequent); if (node.alternate) visit(node.alternate); break;
    case 'ForOfStatement': {
      check(node,!node.await && node.left.type === 'VariableDeclaration' && node.left.kind !== 'var');
      const local = new Set(scope);
      declare(node.left.declarations[0].id,local);
      visit(node.right); validate(node.body,local); break;
    }
    case 'ReturnStatement': if (node.argument) visit(node.argument); break;
    case 'EmptyStatement': break;
    case 'ExpressionStatement': visit(node.expression); break;
    case 'Literal': check(node,!node.regex && !node.bigint,'请用普通数字或字面量字符串'); break;
    case 'Identifier': check(node,scope.has(node.name),'未定义变量 ' + node.name); break;
    case 'ObjectExpression':
      for (const p of node.properties) {
        check(p,p.kind === 'init' && !p.method && !p.computed);
        key(p,p.key.name ?? p.key.value); visit(p.value);
      }
      break;
    case 'ArrayExpression': for (const item of node.elements) { check(node,item); visit(item); } break;
    case 'TemplateLiteral': node.expressions.forEach(visit); break;
    case 'ConditionalExpression': visit(node.test); visit(node.consequent); visit(node.alternate); break;
    case 'BinaryExpression': check(node,Object.hasOwn(operations,node.operator)); visit(node.left); visit(node.right); break;
    case 'LogicalExpression': visit(node.left); visit(node.right); break;
    case 'UnaryExpression': check(node,Object.hasOwn(unary,node.operator)); visit(node.argument); break;
    case 'AssignmentExpression':
      check(node,['=','+=','-=','*=','/='].includes(node.operator) &&
        ['Identifier','MemberExpression'].includes(node.left.type));
      visit(node.left); visit(node.right); break;
    case 'UpdateExpression': check(node,node.argument.type === 'Identifier'); visit(node.argument); break;
    case 'MemberExpression':
      check(node,!node.optional); visit(node.object);
      if (node.computed) visit(node.property); else key(node,node.property.name);
      break;
    case 'CallExpression': {
      check(node,!node.optional && node.arguments.length <= 32);
      const c = node.callee;
      let callback = false;
      if (c.type === 'Identifier') {
        check(c,functions.has(c.name) || Object.hasOwn(conversions,c.name),'不支持的函数 ' + c.name);
      } else {
        check(c,c.type === 'MemberExpression' && !c.computed && !c.optional);
        const method = key(c,c.property.name);
        if (c.object.type === 'Identifier' && Object.hasOwn(staticMethods,c.object.name)) {
          check(c,staticMethods[c.object.name].includes(method));
        } else {
          visit(c.object);
          callback = callbacks.includes(method);
          check(c,callback || strings.includes(method) || arrays.includes(method),'不支持的方法 ' + method);
        }
      }
      node.arguments.forEach((arg,i) => {
        if (callback && !i) {
          check(arg,arg.type === 'ArrowFunctionExpression' && !arg.async,'回调须使用同步箭头函数');
          const local = new Set(scope);
          for (const p of arg.params) declare(p,local);
          validate(arg.body,local);
        } else visit(arg);
      });
      if (callback) check(node,node.arguments.length >= 1);
      break;
    }
    default: fail(node,'不支持 ' + node.type);
  }
}

function compile(code) {
  const tree = parse(code,{ecmaVersion:2022,locations:true});
  for (const f of tree.body) {
    if (f.type === 'EmptyStatement') continue;
    check(f,f.type === 'FunctionDeclaration' && !f.async && !f.generator,'文件顶层只接受同步函数声明');
    const name = key(f,f.id.name);
    check(f,!functions.has(name) && !Object.hasOwn(conversions,name));
    functions.set(name,f);
  }
  check(tree,functions.get('run')?.params.length === 1,'需要 function run(ctx) 入口');
  for (const f of functions.values()) {
    const scope = new Set(constants.keys());
    for (const p of f.params) declare(p,scope);
    validate(f.body,scope);
  }
}

class Scope {
  constructor(parent) { this.parent = parent; this.slots = new Map(); }
  define(id,value,readOnly = false) { this.slots.set(id.name,{value,readOnly}); }
  slot(id) {
    if (this.slots.has(id.name)) return this.slots.get(id.name);
    if (this.parent) return this.parent.slot(id);
    if (constants.has(id.name)) return {value:constants.get(id.name),readOnly:true};
    fail(id,'变量尚未初始化');
  }
}

function invoke(func,args,parent) {
  const scope = new Scope(parent);
  func.params.forEach((p,i) => scope.define(p,args[i]));
  if (func.body.type !== 'BlockStatement') return execute(func.body,scope);
  return execute(func.body,scope)?.returned;
}

function call(node,scope) {
  const c = node.callee;
  const values = () => node.arguments.map(n => execute(n,scope));
  if (c.type === 'Identifier') {
    if (functions.has(c.name)) return invoke(functions.get(c.name),values());
    return conversions[c.name](...values());
  }
  const method = c.property.name;
  const name = c.object.type === 'Identifier' ? c.object.name : null;
  if (name && Object.hasOwn(staticMethods,name)) {
    const args = values();
    if (name === 'JSON') return method === 'parse' ? JSON.parse(args[0]) : JSON.stringify(args[0]);
    if (name === 'Math') return Math[method](...args);
    if (name === 'Object') return Object[method](...args);
    return Array.isArray(args[0]);
  }
  const receiver = execute(c.object,scope);
  if (typeof receiver === 'string' && strings.includes(method))
    return String.prototype[method].apply(receiver,values());
  check(node,Array.isArray(receiver),'该值不支持 ' + method);
  if (callbacks.includes(method)) {
    const rest = node.arguments.slice(1).map(n => execute(n,scope));
    return Array.prototype[method].call(receiver,(...args) => invoke(node.arguments[0],args,scope),...rest);
  }
  check(node,arrays.includes(method));
  return Array.prototype[method].apply(receiver,values());
}

function execute(node,scope) {
  if (--budget < 0) fail(node,'超出计算步数限制');
  const read = n => execute(n,scope);
  switch (node.type) {
    case 'BlockStatement': {
      const local = new Scope(scope);
      for (const statement of node.body) {
        const ret = execute(statement,local);
        if (ret) return ret;
      }
      break;
    }
    case 'VariableDeclaration':
      for (const v of node.declarations) scope.define(v.id,v.init ? read(v.init) : undefined,node.kind === 'const');
      break;
    case 'IfStatement':
      if (read(node.test)) return read(node.consequent);
      if (node.alternate) return read(node.alternate);
      break;
    case 'ForOfStatement': {
      const iterable = read(node.right);
      check(node,Array.isArray(iterable) || typeof iterable === 'string','只能遍历数组或字符串');
      for (const value of iterable) {
        const local = new Scope(scope);
        local.define(node.left.declarations[0].id,value,node.left.kind === 'const');
        const ret = execute(node.body,local);
        if (ret) return ret;
      }
      break;
    }
    case 'ReturnStatement': return {returned:node.argument ? read(node.argument) : undefined};
    case 'EmptyStatement': break;
    case 'ExpressionStatement': read(node.expression); break;
    case 'Literal': return node.value;
    case 'Identifier': return scope.slot(node).value;
    case 'ObjectExpression':
      return Object.fromEntries(node.properties.map(p => [p.key.name ?? p.key.value,read(p.value)]));
    case 'ArrayExpression': return node.elements.map(read);
    case 'TemplateLiteral': {
      let value = node.quasis[0].value.cooked;
      node.expressions.forEach((expr,i) => value += String(read(expr)) + node.quasis[i+1].value.cooked);
      return value;
    }
    case 'ConditionalExpression': return read(node.test) ? read(node.consequent) : read(node.alternate);
    case 'BinaryExpression': return operations[node.operator](read(node.left),read(node.right));
    case 'LogicalExpression': {
      const left = read(node.left);
      if (node.operator === '&&') return left && read(node.right);
      if (node.operator === '||') return left || read(node.right);
      return left ?? read(node.right);
    }
    case 'UnaryExpression': return unary[node.operator](read(node.argument));
    case 'AssignmentExpression': {
      if (node.left.type === 'MemberExpression') {
        // The only writable values are JSON records and array elements.
        // Never assign through a prototype, JS accessor or arbitrary host receiver.
        const item = node.left;
        const target = read(item.object);
        const name = key(item,item.computed ? read(item.property) : item.property.name);
        check(item,target && typeof target === 'object');
        if (Array.isArray(target)) check(item,/^(0|[1-9][0-9]{0,5})$/.test(name) && +name <= target.length);
        const old = Object.hasOwn(target,name) ? target[name] : undefined;
        const value = node.operator === '=' ? read(node.right) : operations[node.operator[0]](old,read(node.right));
        Object.defineProperty(target,name,{value,enumerable:true,writable:true,configurable:true});
        return value;
      }
      const slot = scope.slot(node.left);
      check(node,!slot.readOnly,'不可重新赋值常量');
      return slot.value = node.operator === '=' ? read(node.right) : operations[node.operator[0]](slot.value, read(node.right));
    }
    case 'UpdateExpression': {
      const slot = scope.slot(node.argument);
      check(node,!slot.readOnly,'不可重新赋值常量');
      const old = Number(slot.value);
      slot.value = old + (node.operator === '++' ? 1 : -1);
      return node.prefix ? slot.value : old;
    }
    case 'MemberExpression': {
      const data = read(node.object);
      const property = key(node,node.computed ? read(node.property) : node.property.name);
      check(node,data != null,'读取了空值的属性');
      return Object.hasOwn(data,property) ? data[property] : undefined;
    }
    case 'CallExpression': return call(node,scope);
    default: fail(node,'无法执行该语法');
  }
}

// Bound traversal before JSON serialization, including cyclic or shared data.
function clean(data,depth = 0) {
  if (--budget < 0 || depth > 24) fail(null,'结果超出大小或嵌套限制');
  if (typeof data === 'number' && !Number.isFinite(data)) fail(null,'结果中含有非有限数值');
  if (typeof data === 'string') budget -= data.length;
  if (data && typeof data === 'object') {
    for (const [k,value] of Object.entries(data)) {
      key(null,k); budget -= k.length;
      clean(value,depth+1);
    }
  }
  if (budget < 0) fail(null,'结果过长');
}

try {
  const { code, ctx, validateOnly } = JSON.parse(fs.readFileSync(0,'utf8'));
  compile(code);
  const result = validateOnly ? {} : invoke(functions.get('run'),[ctx]);
  check(null,result && typeof result === 'object' && !Array.isArray(result),'run 必须返回对象');
  clean(result);
  const output = JSON.stringify({result});
  check(null,Buffer.byteLength(output) <= 131072,'输出超过 128 KiB');
  process.stdout.write(output);
} catch (e) {
  const message = e.constructor === Error ? e.message :
    e instanceof SyntaxError ? '语法错误，请检查脚本或 JSON 格式' : '运行失败，请检查输入类型及递归深度';
  process.stdout.write(JSON.stringify({error:message.slice(0,180)}));
}
