import copy
import unittest

from matrix_storage import line, outputs


class MatrixStorageTest(unittest.TestCase):
    def test_exact_batches(self):
        self.assertEqual(outputs(), [56] * 32 + [24] * 32 + [16] * 64 + [8] * 128)
        self.assertEqual(sum(outputs()) * 8, 36864)
        self.assertEqual(sum(outputs(True)) * 8, 24576)

    def test_line(self):
        state = {
            (1, 105, 1): {b"id": b"BaseMetaTileEntity", b"mID": 1120, b"mFacing": 5, b"mStoredEnergy": 3072,
                          b"Inventory": [], b"mFluid": {b"FluidName": b"steam", b"Amount": 3283}},
            (4, 105, 1): {b"id": b"BaseMetaTileEntity", b"mID": 261, b"mMainFacing": 2, b"mFacing": 3,
                          b"mStoredEnergy": 2068, b"Inventory": [], b"mMaxProgresstime": 0, b"mProgresstime": 0},
            (4, 103, 1): {b"id": b"Chest", b"Items": [{b"Slot": 0, b"id": 1, b"Damage": 0, b"Count": 16}]},
        }
        for x in (2, 3):
            state[x, 105, 1] = {b"id": b"BaseMetaPipeEntity", b"mID": 1246, b"mConnections": 48}
        for y in (104, 106):
            state[4, y, 1] = {b"id": b"Hopper", b"Items": []}
        line(state, 0, 16)
        for x, y, key, val in [(1, 105, b"mID", 261), (1, 105, b"mStoredEnergy", 3000),
                               (2, 105, b"mConnections", 32), (4, 105, b"mStoredEnergy", 2067),
                               (4, 105, b"mMaxProgresstime", 128), (4, 105, b"mOutputItem0", {}),
                               (4, 104, b"Items", [1]), (4, 103, b"Items", [])]:
            with self.subTest(x=x, y=y, key=key):
                other = copy.deepcopy(state)
                other[x, y, 1][key] = val
                with self.assertRaises(ValueError):
                    line(other, 0, 16)


if __name__ == "__main__":
    unittest.main()
