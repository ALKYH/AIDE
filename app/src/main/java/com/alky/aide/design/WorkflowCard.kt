package com.alky.aide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

@Composable internal fun WorkflowCard(icon:String,title:String,summary:String,content:@Composable ColumnScope.()->Unit){
    var open by rememberSaveable(title){mutableStateOf(false)}
    SettingsCard {
        top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=summary,onClick={open=!open},
            modifier=Modifier.semantics {stateDescription=if(open)uiString(R.string.pref_expanded) else uiString(R.string.pref_collapsed)},
            startAction={Box(Modifier.padding(end=12.dp)){Glyph(icon,22)}},
            endActions={Glyph(if(open)"up" else "down",18)})
        PanelExpansion(open){Column(Modifier.fillMaxWidth(),content=content)}
    }
}
