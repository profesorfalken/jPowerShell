/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.profesorfalken.jpowershell;

import org.junit.Assert;
import org.junit.Test;

public class PowerShellCodepageTest {

    @Test
    public void mapsCommonCharsetsInBothDirections() {
        Assert.assertEquals("65001", PowerShellCodepage.getIdentifierByCodePageName("UTF-8"));
        Assert.assertEquals("1252", PowerShellCodepage.getIdentifierByCodePageName("windows-1252"));
        Assert.assertEquals("850", PowerShellCodepage.getIdentifierByCodePageName("ibm850"));
        Assert.assertEquals("1200", PowerShellCodepage.getIdentifierByCodePageName("utf-16"));

        Assert.assertEquals("utf-8", PowerShellCodepage.getCodePageNameByIdentifier("65001"));
        Assert.assertEquals("windows-1252", PowerShellCodepage.getCodePageNameByIdentifier("1252"));
        Assert.assertEquals("ibm850", PowerShellCodepage.getCodePageNameByIdentifier("850"));
    }

    @Test
    public void unknownCharsetFallsBackToUtf8() {
        Assert.assertEquals("65001", PowerShellCodepage.getIdentifierByCodePageName("not-a-charset"));
        Assert.assertEquals("65001", PowerShellCodepage.getIdentifierByCodePageName(null));
        Assert.assertNull(PowerShellCodepage.getCodePageNameByIdentifier("not-a-codepage"));
    }
}
