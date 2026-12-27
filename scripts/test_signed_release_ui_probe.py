"""Synthetic UI hierarchy parser checks; no AVD/device calls."""
import importlib.util,pathlib,unittest,xml.etree.ElementTree as ET
p=pathlib.Path(__file__).with_name("signed-release-ui-probe.py")
s=importlib.util.spec_from_file_location("ui",p);m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
def root(body):return ET.fromstring("<hierarchy>"+body+"</hierarchy>")
class UiTests(unittest.TestCase):
    def test_named_target_clickable_ancestor(self):
        r=root('<node package="com.darkline.phone" enabled="true" clickable="true" bounds="[0,10][100,50]"><node package="com.darkline.phone" text="Phone preferences" enabled="true" bounds="[5,15][90,40]"/></node>')
        self.assertEqual(m.clickable(r,["Phone preferences"]),(50,30))
    def test_switch_bound_to_named_row_not_neighbor(self):
        r=root('<node package="com.darkline.phone" text="Vibrate on connection" enabled="true" bounds="[5,20][70,40]"/><node package="com.darkline.phone" enabled="true" checkable="true" checked="false" bounds="[80,15][110,45]"/><node package="com.darkline.phone" enabled="true" checkable="true" checked="true" bounds="[80,50][110,80]"/>')
        self.assertEqual(m.setting(r,["Vibrate on connection"]),(95,30,"false"))
    def test_ambiguous_or_external_label_fails_closed(self):
        r=root('<node package="com.android.systemui" text="Settings" enabled="true" bounds="[0,0][10,10]" clickable="true"/>')
        with self.assertRaises(ValueError):m.clickable(r,["Settings"])
        r=root('<node package="com.darkline.phone" text="Settings" enabled="true" bounds="[0,0][10,10]" clickable="true"/><node package="com.darkline.phone" text="Settings" enabled="true" bounds="[0,0][10,10]" clickable="true"/>')
        with self.assertRaises(ValueError):m.clickable(r,["Settings"])
if __name__=="__main__":unittest.main()
