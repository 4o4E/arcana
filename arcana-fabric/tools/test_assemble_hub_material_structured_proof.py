"""Structured proof contract and exact chunk replay tests (synthetic only)."""

from copy import deepcopy
from io import BytesIO
from pathlib import Path
import sys
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import assemble_hub_material_structured_proof as structured
import assemble_hub_native_registry as registry
import test_assemble_hub_native_registry as native_fixtures
from test_hub_material_structured_routes import RULES, HOPPER_STATE, LOWER_STATE, UPPER_STATE
from test_plan_hub_hopper_door_samples import HOPPER_RAW, LOWER, UPPER, hopper_entity, payload, tick

MANIFEST = structured.receipt_bytes({'entrypoints': {'fabric-gametest': [registry.ENTRYPOINT, structured.ENTRYPOINT]}})
COUNT = native_fixtures.COUNT


def with_structured_maps():
    result = BytesIO()
    maps = {data[0]: (source, structured.TARGETS[source]) for source, data in structured.CONSTRUCTION.items()}
    with ZipFile(BytesIO(native_fixtures.archive())) as old, ZipFile(result, 'w') as new:
        for name in old.namelist():
            contents = old.read(name)
            if name in maps:
                source, target = maps[name]
                contents = structured.receipt_bytes({'sources': {source: target}})
            new.writestr(name, contents)
    return result.getvalue()


class StructuredProofTest(unittest.TestCase):
    def setUp(self):
        self.jar = with_structured_maps()
        self.jar_sha = registry.digest(self.jar)
        self.version, self.maps, declarations = registry.release_contract(self.jar)
        self.rows = {}
        for block in sorted({*declarations, registry.CODE_ONLY}):
            states, cls, properties = [block], 'net.minecraft.world.level.block.Block', {}
            if block == native_fixtures.FIXED:
                cls = 'dev.mcharry.arcana.decor.physical.HubFixedBlock'
            elif block == registry.POTTERY:
                cls = 'dev.mcharry.arcana.decor.material.sample.HubCocoaPotteryBlock'
            for source, target in structured.TARGETS.items():
                if block == target:
                    cls = 'net.minecraft.world.level.block.' + structured.CONSTRUCTION[source][2]
                    states = sorted(structured.expected_product(source).values())
                    properties = {key: sorted(values) for key, values in structured.DOMAINS[source].items()}
            row = dict(id=block, states=states, default_state=states[0], properties=properties, native_class=cls,
                       codec=registry.CODEC, codec_roundtrip=True)
            if block in declarations:
                row['construction'] = declarations[block]
            self.rows[block] = row
        self.identity = dict(minecraft='26.3', data_version=5023, jar_sha256=self.jar_sha, arcana_version=self.version)
        self.observed = dict(self.identity, checks=deepcopy(structured.CHECKS),
                             pairs={source: structured.expected_product(source) for source in structured.TARGETS})

    def log(self, *, mode='normal', footer=None):
        def obs(prefix, obj):
            return native_fixtures.STDO + prefix + registry.stable_json(obj)
        marker = obs(structured.PREFIX, self.observed)
        block_count = len(self.rows)
        lines = [registry.HEADER + self.jar_sha, native_fixtures.INFO + f'{COUNT} tests are now running at position 0, 64, -4!',
                 obs(registry.PREFIX + 'HEADER ', dict(self.identity, block_count=block_count, maps=self.maps)),
                 *(obs(registry.PREFIX + 'BLOCK ', row) for row in self.rows.values()),
                 obs(registry.PREFIX + 'END ', {'block_count': block_count}),
                 native_fixtures.INFO + f'All {COUNT} required tests passed :)']
        if mode == 'normal':
            lines.insert(-1, marker)
        elif mode == 'duplicate':
            lines[-1:-1] = [marker, marker]
        elif mode == 'outside':
            lines.append(marker)
        elif mode == 'wrong_origin':
            lines.insert(-1, marker.replace('[STDOUT]', '[Other]'))
        body = (lines[0] + '\n' + '\r\n'.join(lines[1:]) + '\r\n').encode('ascii')
        seal = dict(exit_code=0, jar_sha256=self.jar_sha, required_tests=COUNT,
                    suite_manifest_sha256=registry.digest(MANIFEST), log_body_sha256=registry.digest(body))
        seal.update(footer or {})
        return body + registry.SUITE.encode('ascii') + structured.receipt_bytes(seal)

    def assemble(self, *, jar_pin=None, log_pin=None, manifest=MANIFEST, **kwargs):
        suite = self.log(**kwargs)
        return structured.assemble(self.jar, suite, manifest, COUNT, jar_sha256=jar_pin or self.jar_sha,
                                   suite_log_sha256=log_pin or registry.digest(suite))

    def route(self, rules=RULES):
        proof = structured.receipt_bytes(self.assemble())
        return structured.StructuredRoute(proof, proof_sha256=registry.digest(proof), jar_sha256=self.jar_sha, rules=rules)

    def test_complete_same_jar_join_returns_only_exact_rules(self):
        receipt = self.assemble()
        self.assertEqual(set(receipt['maps']), {row[0] for row in structured.CONSTRUCTION.values()})
        self.assertEqual(receipt['suite_log_sha256'], registry.digest(self.log()))
        self.assertEqual(receipt['suite_manifest_sha256'], registry.digest(MANIFEST))
        raw = structured.receipt_bytes(receipt)
        rules = structured.certified_rules(raw, proof_sha256=registry.digest(raw), jar_sha256=self.jar_sha)
        self.assertEqual(len(rules), 74)
        self.assertEqual({source: rules[source] for source in RULES}, RULES)
        self.assertNotIn('appearance', receipt)
        with self.assertRaisesRegex(ValueError, 'subset'):
            self.route({LOWER_STATE: RULES[UPPER_STATE]})
        for proof_pin, jar_pin in (('0' * 64, self.jar_sha), (registry.digest(raw), '0' * 64)):
            with self.assertRaises(ValueError):
                structured.certified_rules(raw, proof_sha256=proof_pin, jar_sha256=jar_pin)

    def test_missing_observer_or_unpinned_failed_or_duplicate_suite_is_rejected(self):
        for changed in ({'mode': 'missing'}, {'mode': 'duplicate'}, {'mode': 'outside'}, {'mode': 'wrong_origin'},
                        {'jar_pin': '0' * 64}, {'log_pin': '0' * 64}, {'manifest': native_fixtures.MANIFEST},
                        {'footer': {'exit_code': 1}}, {'footer': {'log_body_sha256': '0' * 64}}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                self.assemble(**changed)

    def test_property_products_and_typed_checks_are_not_inferred(self):
        original = self.observed
        variants = [{'jar_sha256': '0' * 64}, {'data_version': 5023.0},
                    {'checks': dict(structured.CHECKS, hopper_cooldown_native_transfer=1)},
                    {'pairs': {structured.HOPPER: original['pairs'][structured.HOPPER], structured.DOOR: {}}}]
        for changed in variants:
            self.observed = dict(original, **changed)
            with self.subTest(keys=changed.keys()), self.assertRaises(ValueError):
                self.assemble()
        self.observed = original
        self.rows[structured.TARGETS[structured.HOPPER]]['native_class'] = 'net.minecraft.world.level.block.Block'
        with self.assertRaisesRegex(ValueError, 'disagrees'):
            self.assemble()

    def test_chunk_plan_binds_exact_preimage_replacement_rules_and_structure(self):
        hopper, lo, hi = (1, 2, 3), (3, 15, 3), (3, 16, 3)
        raw = payload({hopper: HOPPER_RAW, lo: LOWER, hi: UPPER}, bes=[hopper_entity(hopper, stocked=True)])
        route = self.route()
        replacement, ledger, planned = route.preview(raw, (0, 0))
        self.assertNotEqual(replacement, raw)
        self.assertEqual(ledger['changed'], dict.fromkeys(RULES, 1))
        self.assertEqual(ledger['door_pairs'], [[list(lo), list(hi)]])
        self.assertEqual(planned['ledger_sha256'], registry.digest(structured.receipt_bytes(ledger)))
        self.assertEqual(planned['before_sha256'], registry.digest(raw))
        self.assertEqual(planned['after_sha256'], registry.digest(replacement))
        persisted = structured.decode_json(structured.receipt_bytes(planned))
        self.assertEqual(route.apply(raw, (0, 0), persisted), (replacement, ledger))
        for altered in ({'ledger_sha256': '0' * 64}, {'after_sha256': '0' * 64}, {'external': 0}, {'chunk': [0, 1]}):
            with self.subTest(altered=altered), self.assertRaisesRegex(ValueError, 'no longer matches'):
                route.apply(raw, (0, 0), dict(planned, **altered))
        changed = payload({hopper: HOPPER_RAW, lo: LOWER, hi: UPPER}, bes=[hopper_entity(hopper, stocked=True)],
                          fluid_ticks=[tick((5, 1, 5))])
        self.assertEqual(route.preview(changed, (0, 0))[1], ledger)  # Non-target typed bytes still bind the plan.
        with self.assertRaisesRegex(ValueError, 'no longer matches'):
            route.apply(changed, (0, 0), planned)
        with self.assertRaisesRegex(ValueError, 'no longer matches'):
            self.route({k: v for k, v in RULES.items() if k != HOPPER_STATE}).apply(raw, (0, 0), planned)

    def test_hold_stays_bound_and_no_inferred_half_can_be_applied(self):
        hopper, lo = (1, 2, 3), (3, 15, 3)
        raw = payload({hopper: HOPPER_RAW, lo: LOWER})
        route = self.route()
        replacement, ledger, planned = route.preview(raw, (0, 0))
        self.assertIsNone(replacement)
        self.assertEqual(ledger['retained'][HOPPER_STATE], {'missing_hopper_block_entity': 1})
        self.assertEqual(ledger['retained'][LOWER_STATE], {'missing_saved_door_partner': 1})
        self.assertEqual(planned['before_sha256'], planned['after_sha256'])
        self.assertEqual(route.apply(raw, (0, 0), planned), (None, ledger))
        with self.assertRaisesRegex(ValueError, 'no longer matches'):
            route.apply(raw, (0, 0), planned, external=True)


if __name__ == '__main__':
    unittest.main()
