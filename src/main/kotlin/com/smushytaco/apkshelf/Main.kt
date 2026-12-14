package com.smushytaco.apkshelf

import com.smushytaco.apkshelf.cli.Cli
import javafx.application.Application
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.isEmpty()) Application.launch(ShelfApp::class.java)
    else exitProcess(Cli().execute(args))
}
