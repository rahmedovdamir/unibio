import hooks from 'eslint-plugin-react-hooks';
const jsx = { rules: { 'bound-components': { meta: { schema: [] }, create(context) {
  return { JSXOpeningElement(node) {
    const name = node.name;
    if (name.type !== 'JSXIdentifier' || !/^[A-Z]/.test(name.name)) return;
    for (let scope = context.sourceCode.getScope(node); scope; scope = scope.upper) {
      if (scope.set.has(name.name)) return;
    }
    context.report({ node: name, message: 'JSX component "{{name}}" is not defined.', data: { name: name.name } });
  } };
} } } };
const globals = Object.fromEntries('AbortController BarcodeDetector cancelAnimationFrame clearTimeout Date DOMException document fetch globalThis HTMLElement Intl navigator process requestAnimationFrame ResizeObserver Response setTimeout URL URLSearchParams window'.split(' ').map(key => [key, 'readonly']));
export default [
  { ignores: ['dist/**', 'node_modules/**'] },
  { files: ['**/*.{js,jsx}'], languageOptions: { parserOptions: { ecmaFeatures: { jsx: true } }, globals },
    plugins: { 'react-hooks': hooks, unibio: jsx },
    rules: { 'unibio/bound-components': 'error', 'no-undef': 'error', 'no-unreachable': 'error', 'no-console': 'error',
      'react-hooks/rules-of-hooks': 'error', 'react-hooks/exhaustive-deps': 'warn' } },
];
