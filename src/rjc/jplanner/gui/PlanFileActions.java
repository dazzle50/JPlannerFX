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

package rjc.jplanner.gui;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.function.Function;

import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TextArea;
import javafx.stage.FileChooser;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.storage.PlanFile;
import rjc.jplanner.storage.PlanLoadResult;
import rjc.jplanner.storage.PlanLoadResult.Outcome;
import rjc.table.Utils;
import rjc.table.data.types.DateTime;
import rjc.table.signal.ObservableStatus.Level;

/*************************************************************************************************/
/************************* Desktop actions for opening and saving plans ***************************/
/*************************************************************************************************/

public final class PlanFileActions
{
  /***************************************** constructor *****************************************/
  private PlanFileActions()
  {
    // keep file actions available through named operations
  }

  /******************************************* newPlan *******************************************/
  public static void newPlan( PlanContext context )
  {
    // resolve unsaved changes and prepare fresh defaults before replacing the active plan
    if ( !context.getGui().confirmUnsavedChanges( "New plan", "Do you want to save before starting new?" ) )
      return;

    var plan = new Plan();
    plan.initialise();
    context.getGui().closePlanWindows();
    context.replacePlan( plan );
    context.getStatus().update( Level.INFO, "New plan created" );
  }

  /******************************************** open *********************************************/
  public static void open( PlanContext context )
  {
    // ask for a source and read it before asking whether it may replace the active plan
    FileChooser chooser = fileChooser( context, "Open plan" );
    File file = chooser.showOpenDialog( context.getGui().getWindow() );
    if ( file != null )
      open( context, file.toPath(), true );
  }

  /****************************************** loadDefault ****************************************/
  static void loadDefault( PlanContext context, Path directory )
  {
    // fall back when no candidate exists, and respect a declined recovery at startup
    var result = read( context, directory.resolve( "!default.xml" ) );
    if ( result == null )
      result = read( context, directory.resolve( "../!default.xml" ) );
    if ( result != null )
      open( context, result, false );
  }

  /******************************************** load *********************************************/
  public static boolean load( PlanContext context, Path source )
  {
    // load a supplied path when the caller has already authorised replacement
    return open( context, source, false );
  }

  /******************************************** open *********************************************/
  static boolean open( PlanContext context, Path source, boolean confirmReplacement )
  {
    // build the candidate before closing windows or changing the active plan
    var result = read( context, source );
    return result != null && open( context, result, confirmReplacement );
  }

  /******************************************** read *********************************************/
  private static PlanLoadResult read( PlanContext context, Path source )
  {
    // report access or parsing failures while keeping the active plan available
    Utils.trace( "Starting to read '" + source + "'" );
    PlanLoadResult result;
    try
    {
      result = PlanFile.read( source );
    }
    catch ( IOException | RuntimeException exception )
    {
      loadFailed( context, source, exception );
      return null;
    }
    if ( result.outcome() == Outcome.FAILED )
    {
      loadFailed( context, source, result.failure() );
      return null;
    }
    return result;
  }

  /******************************************** open *********************************************/
  private static boolean open( PlanContext context, PlanLoadResult result, boolean confirmReplacement )
  {
    // ask about prefix recovery before committing edits or prompting about the current plan
    if ( result.outcome() == Outcome.RECOVERY_AVAILABLE && !confirmPrefix( context, result ) )
      return false;

    // confirm unsaved changes only after the selected file has been read
    if ( confirmReplacement )
    {
      var previousSave = context.getPlan().getSavedWhen();
      if ( !context.getGui().confirmUnsavedChanges( "Open plan", "Do you want to save before opening another plan?" ) )
        return false;

      // reload only when a successful save replaced the source being opened
      var active = context.getPlan();
      if ( previousSave != active.getSavedWhen()
          && isSameFile( result.source(), Path.of( active.getFileLocation(), active.getFilename() ) ) )
        return open( context, result.source(), false );
    }
    else
      context.getGui().finishEditing();

    context.getGui().closePlanWindows();
    context.replaceLoadedPlan( result );

    if ( result.outcome() == Outcome.RECOVERY_AVAILABLE )
      context.getStatus().update( Level.WARNING, "Opened recovered plan. See File → Recovery Report…" );
    else if ( result.outcome() == Outcome.LOADED_WITH_WARNINGS )
      context.getStatus().update( Level.WARNING, "Opened with warnings. See File → Recovery Report…" );
    else
      context.getStatus().update( Level.INFO, "Opened '" + result.source() + "'" );
    Utils.trace( "Successfully read '" + result.source() + "'", result.plan(), "issues=", result.diagnostics().size() );
    return true;
  }

  /****************************************** loadFailed *****************************************/
  private static void loadFailed( PlanContext context, Path source, Exception exception )
  {
    // let startup or the caller handle failure while keeping the active plan available
    context.getStatus().update( Level.ERROR, "Error reading '" + source + "' : " + exception.getMessage() );
    Utils.trace( "ERROR reading '" + source + "'", exception );
  }

  /****************************************** isSameFile ******************************************/
  private static boolean isSameFile( Path source, Path saved )
  {
    // recognise aliases when a save during the confirmation could have replaced the pending source
    try
    {
      return source.toFile().getCanonicalFile().equals( saved.toFile().getCanonicalFile() );
    }
    catch ( IOException exception )
    {
      return source.toAbsolutePath().normalize().equals( saved.toAbsolutePath().normalize() );
    }
  }

  /***************************************** confirmPrefix ****************************************/
  private static boolean confirmPrefix( PlanContext context, PlanLoadResult result )
  {
    // show the parser location and recovery details before asking for an explicit choice
    var open = new ButtonType( "Open Recovered Plan", ButtonData.OK_DONE );
    var alert = new Alert( AlertType.WARNING, "", open, ButtonType.CANCEL );
    alert.initOwner( context.getGui().getWindow() );
    alert.setTitle( "Recover Plan" );
    alert.setHeaderText( "XML reading stopped before the end of " + result.source() );
    var pane = alert.getDialogPane();
    pane.setContent( recoveryDetails( result ) );
    ( (Button) pane.lookupButton( open ) ).setDefaultButton( false );
    ( (Button) pane.lookupButton( ButtonType.CANCEL ) ).setDefaultButton( true );
    alert.setResizable( true );
    return alert.showAndWait().orElse( ButtonType.CANCEL ) == open;
  }

  /***************************************** saveCurrent *****************************************/
  public static boolean saveCurrent( PlanContext context )
  {
    // choose a new destination for unnamed plans and plans recovered with changes
    return saveCurrent( context, chooser -> chooser.showSaveDialog( context.getGui().getWindow() ) );
  }

  /***************************************** saveCurrent *****************************************/
  static boolean saveCurrent( PlanContext context, Function<FileChooser, File> chooseDestination )
  {
    // keep menu, shortcut and unsaved-changes saves on the same destination policy
    Plan plan = context.getPlan();
    if ( context.needsRecoveredCopy() || plan.getFilename().isBlank() )
      return saveAs( context, chooseDestination );

    return save( context, Path.of( plan.getFileLocation(), plan.getFilename() ) );
  }

  /******************************************** saveAs *******************************************/
  public static boolean saveAs( PlanContext context )
  {
    // ask for a destination even for a plan that already has a filename
    return saveAs( context, chooser -> chooser.showSaveDialog( context.getGui().getWindow() ) );
  }

  /******************************************** saveAs *******************************************/
  private static boolean saveAs( PlanContext context, Function<FileChooser, File> chooseDestination )
  {
    // finish pending edits before opening a chooser and suggest a different name for repaired data
    context.getGui().finishEditing();
    FileChooser chooser = fileChooser( context, "Save plan" );
    String filename = context.getPlan().getFilename();
    if ( context.needsRecoveredCopy() )
    {
      int extension = filename.lastIndexOf( '.' );
      filename = extension > 0 ? filename.substring( 0, extension ) + "-recovered" + filename.substring( extension )
          : filename + "-recovered.xml";
    }
    chooser.setInitialFileName( filename );

    File file = chooseDestination.apply( chooser );
    return file != null && save( context, file.toPath() );
  }

  /******************************************** save *********************************************/
  public static boolean save( PlanContext context, Path destination )
  {
    // finish edits after any chooser returns, including edits in additional plan windows
    context.getGui().finishEditing();
    Plan plan = context.getPlan();
    String savedBy = System.getProperty( "user.name", "" );
    DateTime savedWhen = DateTime.now();
    Path written;
    Utils.trace( "Starting to write '" + destination + "'" );
    try
    {
      if ( context.needsRecoveredCopy() && !confirmRecoveryDestination( context, destination ) )
        return false;
      // include a queued calculation so its result does not dirty the plan immediately after saving
      context.applyPendingSchedule();
      written = PlanFile.write( plan, destination, savedBy, savedWhen );
    }
    catch ( Exception exception )
    {
      // retain the save state when the write fails
      Utils.trace( "ERROR writing '" + destination + "'", exception );
      context.getStatus().update( Level.ERROR, "Error writing to '" + destination + "' : " + exception.getMessage() );
      return false;
    }

    // publish the same metadata written to XML only after the destination has been replaced
    plan.setFilename( written.getFileName().toString() );
    plan.setFileLocation( written.getParent().toString() );
    plan.setSavedBy( savedBy );
    plan.setSavedWhen( savedWhen );
    context.markSaved();
    context.getGui().refreshPlanDetails();
    context.getStatus().update( Level.INFO, "Saved '" + written + "'" );
    Utils.trace( "Successfully wrote '" + written + "'" );
    return true;
  }

  /*********************************** confirmRecoveryDestination ********************************/
  private static boolean confirmRecoveryDestination( PlanContext context, Path destination ) throws IOException
  {
    // compare canonical paths so selecting the source through an alias still requires confirmation
    Path source = context.recoveryReportProperty().get().source();
    if ( !source.toFile().getCanonicalFile().equals( destination.toFile().getCanonicalFile() ) )
      return true;

    var replace = new ButtonType( "Replace Original" );
    var alert = new Alert( AlertType.CONFIRMATION, "The recovered plan will replace " + source + ".", replace,
        ButtonType.CANCEL );
    alert.initOwner( context.getGui().getWindow() );
    alert.setTitle( "Replace Original Plan" );
    alert.setHeaderText( "Replace the original plan with the recovered copy?" );
    return alert.showAndWait().orElse( ButtonType.CANCEL ) == replace;
  }

  /***************************************** fileChooser *****************************************/
  private static FileChooser fileChooser( PlanContext context, String title )
  {
    // use the current plan's location and the standard plan file filters
    var chooser = new FileChooser();
    chooser.setTitle( title );
    File directory = new File( context.getPlan().getFileLocation() );
    if ( directory.isDirectory() )
      chooser.setInitialDirectory( directory );
    chooser.getExtensionFilters().addAll( new FileChooser.ExtensionFilter( "JPlannerFX files (*.xml)", "*.xml" ),
        new FileChooser.ExtensionFilter( "All files (*.*)", "*.*" ) );
    return chooser;
  }

  /************************************** showRecoveryReport *************************************/
  public static void showRecoveryReport( PlanContext context )
  {
    // show a selectable snapshot of the load issues and original source
    PlanLoadResult report = context.recoveryReportProperty().get();
    if ( report == null )
      return;

    var alert = new Alert( AlertType.INFORMATION );
    alert.initOwner( context.getGui().getWindow() );
    alert.setTitle( "Recovery Report" );
    alert.setHeaderText( "Opened from " + report.source() );
    alert.getDialogPane().setContent( recoveryDetails( report ) );
    alert.setResizable( true );
    alert.showAndWait();
  }

  /**************************************** recoveryDetails ***************************************/
  private static TextArea recoveryDetails( PlanLoadResult report )
  {
    // display the same selectable diagnostics before and after a recovered plan is opened
    var text = new StringBuilder();
    var counts = new LinkedHashMap<String, Integer>();
    for ( var issue : report.diagnostics() )
      counts.merge( issue.section(), 1, Integer::sum );
    if ( report.diagnostics().size() > 1 )
    {
      text.append( "Issues by section" );
      counts.forEach( ( section, count ) -> text.append( "\n" ).append( section ).append( " · " ).append( count ) );
    }

    for ( var issue : report.diagnostics() )
    {
      if ( !text.isEmpty() )
        text.append( "\n\n" );
      text.append( issue.section() );
      if ( issue.recordId() != null )
        text.append( " · Record " ).append( issue.recordId() );
      if ( issue.field() != null )
        text.append( " · " ).append( issue.field() );
      if ( issue.line() > 0 )
      {
        text.append( " · Line " ).append( issue.line() );
        if ( issue.column() > 0 )
          text.append( ", column " ).append( issue.column() );
      }
      if ( issue.savedValue() != null )
        text.append( "\nSaved value = " ).append( issue.savedValue() );
      if ( issue.reason() != null )
        text.append( "\n" ).append( issue.reason() );
      text.append( "\n" ).append( issue.action() );
    }

    var details = new TextArea( text.toString() );
    details.setEditable( false );
    details.setWrapText( true );
    details.setPrefColumnCount( 70 );
    details.setPrefRowCount( 16 );

    return details;
  }
}
