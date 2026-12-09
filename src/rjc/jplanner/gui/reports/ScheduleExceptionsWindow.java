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

package rjc.jplanner.gui.reports;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import rjc.jplanner.Main;
import rjc.jplanner.gui.reports.ScheduleExceptionsData.Filter;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.table.data.types.DateTime;
import rjc.table.view.TableView;
import rjc.table.view.axis.TableAxis;
import rjc.table.view.cell.CellDrawer;

/*************************************************************************************************/
/********************* Window for inspecting scheduling failures and warnings *********************/
/*************************************************************************************************/

public final class ScheduleExceptionsWindow extends Stage
{
  private final Plan                   m_plan;                                            // plan displayed by this window
  private final ScheduleExceptionsData m_data;                                            // retained exceptions shown in the table
  private final TableView              m_table;                                           // table with the report rows
  private final ComboBox<Filter>       m_filter    = new ComboBox<>();                    // selected type of exception
  private final TextField              m_search    = new TextField();                     // search across tasks and reasons
  private final CheckBox               m_summaries = new CheckBox( "Include summaries" ); // whether to include summary rows
  private final Label                  m_preflight = new Label();                         // latest preflight rejection banner
  private final Label                  m_status    = new Label();                         // schedule status and plan-level reason
  private final Label                  m_empty     = new Label();                         // message when the visible report has no rows
  private final TextArea               m_reason    = new TextArea();                      // complete reason for the focused table row

  /***************************************** constructor *****************************************/
  public ScheduleExceptionsWindow( Plan plan )
  {
    // build an independent report with filters and a selectable explanation for the focused row
    m_plan = plan;
    m_data = new ScheduleExceptionsData( plan );
    m_table = createTable();
    setTitle( "Schedule Exceptions" );
    if ( Main.getIcon() != null )
      getIcons().add( Main.getIcon() );

    m_filter.setItems( FXCollections.observableArrayList( Filter.values() ) );
    m_filter.setValue( Filter.ALL );
    var filterLabel = new Label( "Exception" );
    filterLabel.setLabelFor( m_filter );
    var searchLabel = new Label( "Search" );
    searchLabel.setLabelFor( m_search );
    m_search.setPromptText( "Task or reason" );
    HBox.setHgrow( m_search, Priority.ALWAYS );
    var controls = new HBox( 8, filterLabel, m_filter, searchLabel, m_search, m_summaries );
    controls.setAlignment( Pos.CENTER_LEFT );

    m_preflight.setWrapText( true );
    m_preflight.setMaxWidth( Double.MAX_VALUE );
    m_preflight.setPadding( new Insets( 6, 8, 6, 8 ) );
    m_preflight.setStyle( "-fx-background-color: derive(-fx-control-inner-background, -8%); -fx-font-weight: bold;" );
    m_preflight.managedProperty().bind( m_preflight.visibleProperty() );
    m_status.setWrapText( true );
    m_empty.managedProperty().bind( m_empty.visibleProperty() );
    var header = new VBox( 8, m_preflight, m_status, controls, m_empty );
    header.setPadding( new Insets( 8 ) );

    var reasonLabel = new Label( "Reason" );
    reasonLabel.setLabelFor( m_reason );
    m_reason.setEditable( false );
    m_reason.setWrapText( true );
    m_reason.setPrefRowCount( 3 );
    m_reason.setPromptText( "Select an exception to see the full reason." );
    var details = new VBox( 4, reasonLabel, m_reason );
    details.setPadding( new Insets( 8 ) );

    setScene( new Scene( new BorderPane( m_table, header, null, details, null ), 1160, 550 ) );
    m_filter.valueProperty().addListener( ( _, _, _ ) -> applyFilters() );
    m_search.textProperty().addListener( ( _, _, _ ) -> applyFilters() );
    m_summaries.selectedProperty().addListener( ( _, _, _ ) -> applyFilters() );
    m_table.getFocusCell().addListener( ( _, _ ) -> updateReason() );
    refresh();
  }

  /***************************************** createTable *****************************************/
  private TableView createTable()
  {
    // format report dates as in the plan and align diagnostic text to the left
    var table = new TableView( m_data, "Schedule Exceptions" )
    {
      /*************************************** getCellDrawer ***************************************/
      @Override
      public CellDrawer getCellDrawer()
      {
        // format dates and align the task, exception and reason columns
        return new CellDrawer()
        {
          /*********************************** getTextAlignment ***********************************/
          @Override
          protected Pos getTextAlignment()
          {
            // align text columns while keeping the date columns centred
            return dataColumn >= 0 && dataColumn < 3 ? Pos.CENTER_LEFT : super.getTextAlignment();
          }

          /*************************************** getText ***************************************/
          @Override
          protected String getText()
          {
            // format dates consistently with the other reports
            return value instanceof DateTime time ? ReportTable.formatDate( m_plan, time ) : super.getText();
          }
        };
      }
    };

    ReportTable.configure( table );
    int[] widths = { 200, 180, 300, 150, 150, 150 };
    for ( int column = 0; column < widths.length; column++ )
      table.getColumnsAxis().setNominalSize( column, widths[column] );
    return table;
  }

  /******************************************** refresh ******************************************/
  public void refresh()
  {
    // refresh the retained diagnostics and keep the active filters
    refreshPreflightFailure();
    String status = switch ( m_plan.getScheduleOutcome() )
    {
      case NONE -> "No schedule results";
      case COMPLETE -> "Schedule complete";
      case PARTIAL -> "Schedule partial";
    };
    if ( m_plan.isScheduleOutOfDate() )
      status = "Out of date · " + status;
    String reason = m_plan.getScheduleReason();
    m_status.setText( reason == null ? status : status + "\n" + reason );

    m_data.refresh();
    applyFilters();
  }

  /************************************* refreshPreflightFailure *********************************/
  public void refreshPreflightFailure()
  {
    // show the rejected request above the independent retained schedule status and rows
    String reason = m_plan.getSchedulePreflightFailure();
    m_preflight.setVisible( reason != null );
    String retained = m_plan.getScheduleOutcome() == ScheduleOutcome.NONE ? ""
        : "\nShowing results from the previous run.";
    m_preflight.setText( reason == null ? "" : "Latest scheduling request rejected — " + reason + retained );
  }

  /***************************************** applyFilters ****************************************/
  private void applyFilters()
  {
    // replace the displayed rows and discard any selection from the previous row mapping
    m_table.getSelection().clear();
    m_table.getFocusCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
    m_table.getSelectCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
    m_data.applyFilter( m_filter.getValue(), m_summaries.isSelected(), m_search.getText() );
    m_empty.setVisible( m_data.getRowCount() == 0 && m_plan.getScheduleOutcome() != ScheduleOutcome.NONE );
    m_empty.setText( m_data.hasExceptions() ? "No exceptions match the filters" : "No schedule exceptions" );
    updateReason();
  }

  /***************************************** updateReason ****************************************/
  private void updateReason()
  {
    // display the complete diagnostic for the focused row so it can be read or copied
    int row = m_table.getFocusCell().getRow();
    if ( row >= 0 && row < m_table.getRowsAxis().getCount() )
      row = m_table.getRowsAxis().getDataIndex( row );
    m_reason.setText( m_data.getReason( row ) );
  }
}
