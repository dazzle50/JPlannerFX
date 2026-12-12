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

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Locale;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import rjc.jplanner.Main;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource;
import rjc.table.data.types.DateTime;
import rjc.table.view.TableView;
import rjc.table.view.axis.TableAxis;
import rjc.table.view.cell.CellDrawer;

/*************************************************************************************************/
/******************** Window for inspecting retained resource-task allocations *******************/
/*************************************************************************************************/

public final class AllocationReportWindow extends Stage
{
  private final Plan                     m_plan;                              // plan shown for this window's lifetime
  private final AllocationReportData     m_data;                              // data read by the report table
  private final TableView                m_table;                             // table displaying retained allocation rows
  private final ComboBox<ResourceChoice> m_resourceFilter = new ComboBox<>(); // resource to show, or all resources
  private final Label                    m_status         = new Label();      // schedule status and empty-result message
  private boolean                        m_refreshingFilter;                  // ignore selection events while replacing choices

  // display choice bound to a resource identity, with null representing all resources
  private record ResourceChoice( Resource resource, String label )
  {
    /***************************************** toString ******************************************/
    @Override
    public String toString()
    {
      // display the label in the picker and its popup
      return label;
    }
  }

  /***************************************** constructor *****************************************/
  public AllocationReportWindow( Plan plan )
  {
    // build an independent report with the application's table view and a resource picker
    m_plan = plan;
    m_data = new AllocationReportData( plan );
    setTitle( "Resource Task Allocations" );
    if ( Main.getIcon() != null )
      getIcons().add( Main.getIcon() );

    var resourceLabel = new Label( "Resource" );
    resourceLabel.setLabelFor( m_resourceFilter );
    var controls = new HBox( 8, resourceLabel, m_resourceFilter );
    controls.setAlignment( Pos.CENTER_LEFT );
    controls.setPadding( new Insets( 8 ) );
    m_status.setPadding( new Insets( 6, 8, 6, 8 ) );

    m_table = createTable();
    var contents = new BorderPane( m_table, controls, null, m_status, null );
    setScene( new Scene( contents, 1080, 500 ) );

    m_resourceFilter.setOnAction( event ->
    {
      if ( !m_refreshingFilter )
        refreshTable();
    } );
    refresh();
  }

  /***************************************** createTable *****************************************/
  private TableView createTable()
  {
    // use plan date formatting and keep measured numeric values available at full precision
    var numbers = new DecimalFormat( "0.######", DecimalFormatSymbols.getInstance( Locale.ROOT ) );
    var table = new TableView( m_data, "Resource Task Allocations" )
    {
      /*************************************** getCellDrawer ***************************************/
      @Override
      public CellDrawer getCellDrawer()
      {
        // format and align report cells for display
        return new CellDrawer()
        {
          /*********************************** getTextAlignment ***********************************/
          @Override
          protected Pos getTextAlignment()
          {
            // left-align the Resource and Task columns, including their headers
            if ( dataColumn == 0 || dataColumn == 1 )
              return Pos.CENTER_LEFT;

            return super.getTextAlignment();
          }

          /*************************************** getText ***************************************/
          @Override
          protected String getText()
          {
            // show dates in the plan format and use scientific notation when a value would round to zero
            if ( value instanceof DateTime time )
              return ReportTable.formatDate( m_plan, time );
            if ( value instanceof Double number && ( number == 0.0 || number >= 0.000001 ) )
              return numbers.format( number );
            return super.getText();
          }
        };
      }
    };

    // use report-owned row order and keep all allocation columns visible
    ReportTable.configure( table );
    int[] widths = { 160, 230, 150, 150, 65, 95, 95 };
    for ( int column = 0; column < widths.length; column++ )
      table.getColumnsAxis().setNominalSize( column, widths[column] );
    installBoundsHelp( table );
    return table;
  }

  /*************************************** installBoundsHelp *************************************/
  private static void installBoundsHelp( TableView table )
  {
    // explain stored date-time boundaries on the two headers, including for stale results
    String text = "Start and End mark the first and last occupied boundaries. The span can include calendar breaks. "
        + "The work columns show the measured totals for the row.";
    var help = new Tooltip();
    help.setWrapText( true );
    help.setMaxWidth( 360 );
    var overlay = table.getCanvas().getOverlay();
    overlay.addEventFilter( MouseEvent.MOUSE_MOVED, event ->
    {
      var point = table.sceneToLocal( event.getSceneX(), event.getSceneY() );
      int column = table.getColumnIndex( (int) point.getX() );
      boolean onHeader = point.getY() >= 0 && point.getY() < table.getHeaderHeight()
          && point.getX() >= table.getHeaderWidth() && point.getX() < table.getCanvas().getWidth() && column >= 0
          && column < table.getColumnsAxis().getCount();
      int dataColumn = onHeader ? table.getColumnsAxis().getDataIndex( column ) : TableAxis.INVALID;
      String next = dataColumn == 2 || dataColumn == 3 ? text : "";
      if ( next.equals( help.getText() ) )
        return;

      help.hide();
      Tooltip.uninstall( overlay, help );
      help.setText( next );
      if ( !next.isEmpty() )
        Tooltip.install( overlay, help );
    } );
  }

  /******************************************** refresh ******************************************/
  public void refresh()
  {
    // preserve the selected resource by identity when refreshing the plan's resource choices
    var selected = m_resourceFilter.getValue();
    var choices = new ArrayList<ResourceChoice>();
    var all = new ResourceChoice( null, "All resources" );
    choices.add( all );
    var next = all;
    for ( int row = 0; row < m_plan.getResources().size(); row++ )
    {
      Resource resource = m_plan.getResource( row );
      // older files can leave the reserved Unassigned resource blank
      if ( row == 0 || !resource.isBlank() )
      {
        var choice = new ResourceChoice( resource, AllocationReportData.resourceLabel( m_plan, resource ) );
        choices.add( choice );
        if ( selected != null && selected.resource() == resource )
          next = choice;
      }
    }

    if ( !m_resourceFilter.getItems().equals( choices ) )
    {
      m_refreshingFilter = true;
      try
      {
        m_resourceFilter.getItems().setAll( choices );
        m_resourceFilter.setValue( next );
      }
      finally
      {
        m_refreshingFilter = false;
      }
    }
    refreshTable();
  }

  /***************************************** refreshTable ****************************************/
  private void refreshTable()
  {
    // clear cell positions before replacing the rows selected by the current resource filter
    m_table.getSelection().clear();
    m_table.getFocusCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
    m_table.getSelectCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );

    var choice = m_resourceFilter.getValue();
    m_data.refresh( choice == null ? null : choice.resource() );
    String status = switch ( m_plan.getScheduleOutcome() )
    {
      case NONE -> "No schedule results";
      case COMPLETE -> "Schedule complete";
      case PARTIAL -> "Schedule partial";
    };

    if ( m_plan.isScheduleOutOfDate() )
      status = "Out of date · " + status;
    if ( m_data.getRowCount() == 0 && m_plan.getScheduleOutcome() != Plan.ScheduleOutcome.NONE )
      status += m_plan.hasAllocationResults() ? " · No recorded allocations" : " · Allocation results unavailable";

    m_status.setText( status );
  }
}
