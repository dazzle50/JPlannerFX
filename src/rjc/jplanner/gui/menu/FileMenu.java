/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.gui.menu;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyCombination.Modifier;
import javafx.stage.WindowEvent;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.gui.PlanFileActions;

/*************************************************************************************************/
/**************************** File menu for main application menu bar ****************************/
/*************************************************************************************************/

public class FileMenu extends Menu
{
  private static Modifier CONTROL = KeyCombination.CONTROL_DOWN;

  private PlanContext     m_context;

  /***************************************** constructor *****************************************/
  public FileMenu( PlanContext context )
  {
    // construct file menu for main window menu bar
    setText( "File" );
    m_context = context;

    getItems().add( newPlan() );
    getItems().add( open() );
    getItems().add( save() );
    getItems().add( saveAs() );
    getItems().add( recoveryReport() );
    getItems().add( new SeparatorMenuItem() );
    getItems().add( printPreview() );
    getItems().add( print() );
    getItems().add( new SeparatorMenuItem() );
    getItems().add( exit() );
  }

  /******************************************* newPlan *******************************************/
  private MenuItem newPlan()
  {
    // start a new plan
    MenuItem fileNew = new MenuItem( "New" );
    fileNew.setAccelerator( new KeyCodeCombination( KeyCode.N, CONTROL ) );
    fileNew.setOnAction( event -> PlanFileActions.newPlan( m_context ) );
    return fileNew;
  }

  /******************************************** open *********************************************/
  private MenuItem open()
  {
    // open a plan file
    MenuItem fileOpen = new MenuItem( "Open..." );
    fileOpen.setAccelerator( new KeyCodeCombination( KeyCode.O, CONTROL ) );
    fileOpen.setOnAction( event -> PlanFileActions.open( m_context ) );
    return fileOpen;
  }

  /******************************************** save *********************************************/
  private MenuItem save()
  {
    // save plan to file
    MenuItem fileSave = new MenuItem( "Save" );
    fileSave.setAccelerator( new KeyCodeCombination( KeyCode.S, CONTROL ) );
    fileSave.setOnAction( event -> PlanFileActions.saveCurrent( m_context ) );
    return fileSave;
  }

  /******************************************* saveAs ********************************************/
  private MenuItem saveAs()
  {
    // save plan to a new file
    MenuItem fileSaveAs = new MenuItem( "Save As..." );
    fileSaveAs.setOnAction( event -> PlanFileActions.saveAs( m_context ) );
    return fileSaveAs;
  }

  /**************************************** recoveryReport ***************************************/
  private MenuItem recoveryReport()
  {
    // enable the report for as long as its plan is active
    MenuItem report = new MenuItem( "Recovery Report..." );
    report.disableProperty().bind( m_context.recoveryReportProperty().isNull() );
    report.setOnAction( event -> PlanFileActions.showRecoveryReport( m_context ) );
    return report;
  }

  /**************************************** printPreview *****************************************/
  private MenuItem printPreview()
  {
    // show print preview
    MenuItem filePrintPreview = new MenuItem( "Print preview..." );
    filePrintPreview.setDisable( true );
    return filePrintPreview;
  }

  /******************************************** print ********************************************/
  private MenuItem print()
  {
    // print
    MenuItem filePrint = new MenuItem( "Print..." );
    filePrint.setDisable( true );
    return filePrint;
  }

  /******************************************** exit *********************************************/
  private MenuItem exit()
  {
    // exit the application
    MenuItem fileExit = new MenuItem( "Exit" );
    fileExit.setAccelerator( new KeyCodeCombination( KeyCode.Q, CONTROL ) );
    fileExit.setOnAction( event ->
    {
      // use the same cancellable close request as the main window's close button
      var window = m_context.getGui().getWindow();
      window.fireEvent( new WindowEvent( window, WindowEvent.WINDOW_CLOSE_REQUEST ) );
    } );
    return fileExit;
  }

}
