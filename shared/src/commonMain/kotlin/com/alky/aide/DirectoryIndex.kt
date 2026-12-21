package com.alky.aide

class DirectoryIndex(val sourceFiles:Set<String>,val folders:Set<String>,val paths:List<String>){
    private val children=paths.groupBy {it.substringBeforeLast('/',"")}

    val lastChildren=children.values.mapTo(hashSetOf()){it.last()}
    fun childrenOf(path:String)=children[path].orEmpty()

    fun visible(expanded:Set<String>):List<String> = buildList {
        val pending=ArrayDeque(children[""].orEmpty().asReversed())
        while(pending.isNotEmpty()){
            val path=pending.removeLast()
            add(path)
            if(path in expanded)pending.addAll(children[path].orEmpty().asReversed())
        }
    }
}

fun directoryParents(path:String):List<String>{
    val result=mutableListOf<String>()
    var slash=path.indexOf('/')
    while(slash>=0){
        result.add(path.substring(0,slash))
        slash=path.indexOf('/',slash+1)
    }
    return result
}

fun indexDirectory(names:Set<String>, folders:Set<String> = names.flatMap(::directoryParents).toSet()):DirectoryIndex {
    // Build the folder-first ordering key once per entry, outside composition.
    val paths=(folders+names).map {path->
        var prefix=""
        val key=path.split('/').joinToString("/") {part->
            prefix=if(prefix.isEmpty())part else "$prefix/$part"
            (if(prefix in folders)"0" else "1")+part
        }
        key to path
    }.sortedBy {it.first}.map {it.second}
    return DirectoryIndex(names,folders,paths)
}
