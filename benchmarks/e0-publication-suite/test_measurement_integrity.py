from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import run_online_microsecend_benchmark as micro
import run_wavef_local_benchmarks as local
from measurement_provenance import read_job_telemetry, sha256_file


class MeasurementIntegrityTest(unittest.TestCase):
    def test_page_boundaries_consume_the_final_cursor(self):
        for total in (0, 4999, 5000, 5001, 5003, 7231):
            with self.subTest(total=total):
                def fake_http(_url, _method, _path, body):
                    start = int(body['page'].get('cursor', 0))
                    end = min(start + body['page']['size'], total)
                    return {'data': {'items': [{'identity': i} for i in range(start, end)],
                                     'continuation': str(end) if end < total else None,
                                     'bounds': {'stopReason': 'OUTPUT' if end < total else 'NONE'}}}

                with patch.object(micro, 'http_json', side_effect=fake_http):
                    rows = list(micro.fetch_paged('url', 'graph', 'entities', {'context': 'root'}))
                self.assertEqual(total, len(rows))
                self.assertEqual(list(range(total)), [row['identity'] for row in rows])

    def test_repeated_cursor_terminates_with_a_typed_error(self):
        def fake_http(*args):
            if request.call_count > 2:
                self.fail('Requested an already visited cursor')
            return {'data': {'items': [{'identity': request.call_count}], 'continuation': 'same'}}

        with patch.object(micro, 'http_json', side_effect=fake_http) as request:
            with self.assertRaisesRegex(RuntimeError, 'CURSOR_REPEATED'):
                list(micro.fetch_paged('url', 'graph', 'entities', {'context': 'root'}))

    def test_terminal_page_must_reconcile_with_the_exact_total(self):
        page = {'items': [{'identity': 1}], 'bounds': {'stopReason': 'OUTPUT'}}
        with patch.object(micro, 'http_json', return_value={'data': {**page, 'exactTotal': 1}}):
            self.assertEqual([{'identity': 1}], list(micro.fetch_paged('url', 'graph', 'entities', {})))
        with patch.object(micro, 'http_json', return_value={'data': {**page, 'exactTotal': 2}}):
            with self.assertRaisesRegex(RuntimeError, 'QUERY_TOTAL_MISMATCH'):
                list(micro.fetch_paged('url', 'graph', 'entities', {}))

    def test_one_failed_context_retains_its_prefix_and_other_contexts(self):
        def fake_http(_url, _method, path, body=None, **_kwargs):
            if path == '/api/v1/graphs/graph':
                return {'data': {'contexts': [{'identity': key, 'kind': 'java'} for key in ('bad', 'good')]}}
            ctx = body['request']['context']
            kinds = body['request'].get('population', {}).get('nodeKinds', [])
            if ctx == 'bad' and 'cursor' in body['page']:
                raise TimeoutError('timeout')
            if kinds == ['ENDPOINT']:
                return {'data': {'items': [{'identity': ctx, 'kind': 'ENDPOINT', 'canonicalName': '/' + ctx}],
                                 'continuation': 'next' if ctx == 'bad' else None}}
            if 'BUILD_COMPONENT' in kinds:
                return {'data': {'items': [{'identity': 'svc', 'kind': 'BUILD_COMPONENT', 'canonicalName': 'svc', 'module': '.'}]}}
            return {'data': {'items': []}}

        with patch.object(micro, 'http_json', side_effect=fake_http):
            result = micro.extract_topology_from_graph('url', 'graph', 'root')
        self.assertEqual({'/bad', '/good'}, {row['path'] for row in result['raw_endpoints']})
        coverage = result['collection']['endpoint_contexts']
        self.assertEqual((3, 2, 1), (coverage['expected'], coverage['complete'], coverage['failed']))
        self.assertEqual(('bad', 'QUERY_TIMEOUT', 1), tuple(
            coverage['errors'][0][key] for key in ('context', 'code', 'items_read')))
        self.assertEqual('INCOMPLETE', result['collection']['status'])

    def test_incomplete_endpoints_preserve_denominator_and_observed_false_positives(self):
        scores = micro.score_app_predictions(
            gt_comps_raw={'svc'}, gt_conns_raw=set(), gt_endpoints_raw={('svc', '/good'), ('svc', '/missing')},
            pred_names=['svc'], pred_edges=[], pred_endpoints=[('svc', '/good'), ('svc', '/extra')],
            app_dir='example', shared_prefix='',
        )
        micro.mark_incomplete_scores(scores, ['endpoints', 'connections'])
        raw = scores['raw_gt_metrics']
        self.assertEqual((0, 1, 2), tuple(raw['endpoints'][key] for key in ('tp', 'fp', 'fn')))
        self.assertEqual(1, raw['components']['tp'])
        self.assertEqual(0.0, raw['connections']['f1'])
        scores['collection'] = {'incomplete_families': ['endpoints', 'connections']}
        self.assertEqual(0.0, micro.aggregate_rows([scores], 'raw_gt_metrics', 'connections')['micro']['f1'])

    def test_local_job_uses_telemetry_and_keeps_zero_worker_time(self):
        calls = []

        def fake_http(url, **_kwargs):
            calls.append(url)
            if url.endswith('/jobs'):
                return 202, {'data': {'id': 'job'}}
            if url.endswith('/telemetry'):
                return 200, {'data': {'jobId': 'job', 'totalElapsedMillis': 0, 'stageMillis': {'ACQUISITION': 0}, 'stages': []}}
            return 200, {'data': {'state': 'PARTIAL', 'elapsedMillis': 150, 'result': {
                'snapshot': 'snap', 'graph': 'graph', 'gapCount': 1}}}

        with patch.object(local, 'http_json', side_effect=fake_http):
            result = local.run_job('url', setup_id='setup')
        self.assertIn('url/api/v1/analysis/jobs/job/telemetry', calls)
        self.assertEqual({'ACQUISITION': 0}, result['stageMillis'])
        self.assertEqual(0, result['telemetry']['worker_ms'])
        self.assertEqual(150, result['elapsedMillis'])

    def test_output_checkpoint_rejects_incompatible_input(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'checkpoint.json'
            path.write_text('{"measurement_manifest": {"binary": "A"}}', encoding='utf-8')
            with self.assertRaisesRegex(ValueError, 'manifest'):
                micro.load_measurement_output(path, {'binary': 'B'})

    def test_telemetry_distinguishes_queue_worker_and_reused_job(self):
        complete = read_job_telemetry(lambda _path: {'data': {
            'jobId': 'job', 'totalElapsedMillis': 17,
            'stageMillis': {'QUEUED': 5, 'ACQUISITION': 3, 'ANALYSIS': 9},
        }}, 'job')
        self.assertEqual((17, 5, 12, 'COMPLETE'), tuple(
            complete[k] for k in ('server_elapsed_ms', 'queued_ms', 'worker_ms', 'status')))
        reused = read_job_telemetry(lambda _path: {'data': {
            'jobId': 'job', 'totalElapsedMillis': 1, 'reused': True, 'stageMillis': {'QUEUED': 1},
        }}, 'job')
        self.assertEqual(('NOT_APPLICABLE', 'JOB_REUSED'), (reused['status'], reused['code']))
        incomplete = read_job_telemetry(lambda _path: {'data': {
            'jobId': 'job', 'totalElapsedMillis': 17, 'stageMillis': {},
        }}, 'job')
        self.assertEqual('STAGE_TIMINGS_MISSING', incomplete['code'])

    def test_mismatched_snapshots_with_same_graph_are_never_a_valid_pair(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'example.txt'
            path.write_text('', encoding='utf-8')
            app = {'id': 'org/example', 'dir': 'example', 'url': 'https://example.org/example'}
            pin = 'a' * 40
            measurement = {
                'inputs': {app['id']: {'source': {'url': app['url'], 'commit': pin},
                                       'ground_truth': {'file': path.name, 'sha256': sha256_file(path)}}},
                'containers': {'strict': {}}, 'harness': {},
            }
            result = {'state': 'PARTIAL', 'elapsedMillis': 0, 'telemetry': {'status': 'COMPLETE'}}
            replies = [(1, {**result, 'result': {'graph': 'same', 'snapshot': snapshot}})
                       for snapshot in ('snap1', 'snap2')]
            with (patch.object(micro, 'http_json', return_value={'data': {'setup': 'setup'}}),
                  patch.object(micro, 'submit_and_wait', side_effect=replies) as submit,
                  patch.object(micro, 'parse_groundtruth_txt', return_value=({'svc'}, set(), {('svc', '/')})),
                  patch.object(micro, 'extract_topology_from_graph') as extract):
                row = micro.evaluate_app(1, app, 'url', 'strict', path.parent, 30, 'run', measurement=measurement)
            self.assertEqual([pin, pin], [call.kwargs['source_ref'] for call in submit.call_args_list])
            self.assertFalse(row['cold_vs_warm1_sha256_match'])
            self.assertEqual('COLD_WARM_SNAPSHOT_MISMATCH', row['collection']['code'])
            self.assertEqual(1, row['raw_gt_metrics']['endpoints']['fn'])
            extract.assert_not_called()

    def test_wave_p12_telemetry_separation_and_direction_normalization(self):
        scores = micro.score_app_predictions(
            gt_comps_raw={'svc-a', 'svc-b', 'external-website', 'github-repository'},
            gt_conns_raw={('svc-a', 'svc-b')},
            gt_endpoints_raw=set(),
            pred_names=['svc-a', 'svc-b', 'partner-api', 'git-repository'],
            pred_edges=[('svc-b', 'svc-a')],
            pred_endpoints=[],
            external_http_actors={'partner-api'},
        )
        self.assertEqual(0.0, scores['strict_metrics']['connections']['f1'])
        self.assertEqual(1.0, scores['strict_metrics']['connections_direction_normalized']['f1'])
        self.assertIn('external-website', scores['pred_components_canon'])
        self.assertIn('github-repository', scores['pred_components_canon'])
        self.assertEqual(1.0, scores['canon_metrics']['components']['f1'])


if __name__ == '__main__':
    unittest.main()
