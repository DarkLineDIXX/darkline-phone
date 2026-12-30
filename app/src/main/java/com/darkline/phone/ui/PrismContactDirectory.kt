// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.util.Locale

/** Only a UI filter sentinel, never stored in the provider. Null remains “all accounts”. */
internal const val LOCAL_DIRECTORY_ACCOUNT = "\u0000darkline-local"
internal fun matchesDirectoryAccount(row: ContactNumber, account: String?, localName:String?=null, localType:String?=null): Boolean = when(account) {
    null -> true
    LOCAL_DIRECTORY_ACCOUNT -> row.accountName == null || (localName!=null && row.accountName==localName && row.accountType==localType)
    else -> row.accountName == account
}

internal data class PrismDirectory(
    val count: Int, val duplicateCount: Int,
    val favorites: List<ContactNumber>, val sections: Map<String,List<ContactNumber>>,
)

internal fun prismContactDirectory(complete:List<ContactNumber>, matching:List<ContactNumber>, region:String?, locale:Locale,
    hideDuplicates:Boolean, searching:Boolean, favoritesOnly:Boolean, ascending:Boolean):PrismDirectory {
    val directory=contactPresentation(complete,region,locale)
    val allowed=matching.groupBy(ContactNumber::contactId)
    val list=directory.contacts.mapNotNull { rep ->
        val selected=allowed[rep.contactId] ?: return@mapNotNull null
        if((favoritesOnly&&!rep.starred)||(hideDuplicates&&!searching&&rep.contactId in directory.hiddenIds)) null
        else (selected.firstOrNull{it.id==rep.id} ?: selected.first()).let { row -> if(rep.starred && !row.starred)row.copy(starred=true)else row }
    }
    val sorted=if(ascending)list else list.filter{contactSection(it.name,locale)!="#"}.asReversed()+list.filter{contactSection(it.name,locale)=="#"}.asReversed()
    // Favorites are shortcuts, not a reason to remove those letters from the directory.
    return PrismDirectory(sorted.size,directory.hiddenIds.size,if(searching)emptyList()else sorted.filter{it.starred},
        sorted.groupBy{contactSection(it.name,locale)})
}
