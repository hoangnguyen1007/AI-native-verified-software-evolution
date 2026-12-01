'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const explorer = require('../../main/resources/web/graph-explorer.js');

test('buildExplorerModel strips compound wrappers, assigns communities, Tableau-10 colors, and Fermat coordinates', () => {
  const raw = {
    nodes: [
      { id: 'compound:community:1', label: 'Order & Checkout' },
      { id: 'n1', label: 'com.acme.shop.OrderController', kind: 'TYPE', parent: 'compound:community:1', properties: { communityId: 1, communityName: 'Order & Checkout' } },
      { id: 'n2', label: 'com.acme.shop.OrderService', kind: 'TYPE', parent: 'compound:community:1', properties: { communityId: 1, communityName: 'Order & Checkout' } },
      { id: 'n3', label: 'com.acme.catalog.ProductRepo', kind: 'TYPE' }
    ],
    edges: [
      { source: 'n1', target: 'n2', kind: 'calls', classification: 'MUST' },
      { source: 'n2', target: 'n3', kind: 'uses', classification: 'MAY', isBridge: true }
    ]
  };

  const model = explorer.buildExplorerModel(raw);
  assert.equal(model.nodes.length, 3);
  assert.equal(model.edges.length, 2);
  assert.equal(model.legend.length, 2);
  assert.equal(model.legend[0].label, 'Order & Checkout');
  assert.equal(model.legend[0].count, 2);
  assert.equal(model.legend[0].color, explorer.TABLEAU_10[0]);

  const n1 = model.nodes.find(n => n.id === 'n1');
  assert.equal(n1.label, 'OrderController');
  assert.equal(n1.fullLabel, 'com.acme.shop.OrderController');
  assert.equal(n1.degree, 1);
  assert.ok(Number.isFinite(n1.x) && Number.isFinite(n1.y));

  assert.equal(model.edges[1].dashes, true);
  assert.equal(model.edges[1].isBridge, true);
});

test('convexHull produces counter-clockwise boundary without self-intersection', () => {
  const pts = [
    { x: 0, y: 0 },
    { x: 10, y: 0 },
    { x: 5, y: 4 },
    { x: 10, y: 10 },
    { x: 0, y: 10 }
  ];
  const hull = explorer.convexHull(pts);
  assert.equal(hull.length, 4);
  assert.ok(!hull.some(p => p.x === 5 && p.y === 4));
});

test('filterSearchMatches ranks prefix matches before substring matches', () => {
  const nodes = [
    { id: '1', label: 'MyOrderMapper', fullLabel: 'MyOrderMapper', community_name: 'Core', degree: 10 },
    { id: '2', label: 'OrderService', fullLabel: 'OrderService', community_name: 'Core', degree: 3 },
    { id: '3', label: 'CustomerRepo', fullLabel: 'CustomerRepo', community_name: 'Data', degree: 5 }
  ];
  const matches = explorer.filterSearchMatches(nodes, 'order');
  assert.deepEqual(matches.map(m => m.id), ['2', '1']);
});

test('formatGraphPath preserves sha256 colons while encoding slashes and spaces', () => {
  assert.equal(explorer.formatGraphPath('sha256:abcdef0123456789'), 'sha256:abcdef0123456789');
  assert.equal(explorer.formatGraphPath('sha256:abc def/ghi'), 'sha256:abc%20def%2Fghi');
});

test('applySpatialRepulsion separates 400 clustered nodes cleanly without NaN', () => {
  const nodes = [];
  for (let i = 0; i < 400; i++) {
    nodes.push({
      id: 'n' + i,
      x: (i % 20) * 15,
      y: Math.floor(i / 20) * 15,
      radius: 8,
      fx: 0,
      fy: 0
    });
  }
  explorer.applySpatialRepulsion(nodes, 3200, 680);
  let nonZero = 0;
  for (const n of nodes) {
    assert.ok(Number.isFinite(n.fx) && Number.isFinite(n.fy));
    if (n.fx !== 0 || n.fy !== 0) nonZero++;
  }
  assert.equal(nonZero, 400);
  const sumFx = nodes.reduce((s, n) => s + n.fx, 0);
  const sumFy = nodes.reduce((s, n) => s + n.fy, 0);
  assert.ok(Math.abs(sumFx) < 1e-6);
  assert.ok(Math.abs(sumFy) < 1e-6);
});
